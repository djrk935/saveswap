package dev.saveswap.core.zip

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.VfsException
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SafeZipTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var zips: File
    private lateinit var destRoot: File
    private val out = RelPath.of("out")
    private var counter = 0

    @Before
    fun setUp() {
        zips = tmp.newFolder("zips")
        destRoot = tmp.newFolder("dest")
    }

    private fun zip(vararg entries: Pair<String, ByteArray?>) = ZipFixtures.zip(File(zips, "${counter++}.zip"), *entries)

    private fun extract(zip: File, limits: ZipLimits = ZipLimits()) = SafeZip.extract(zip, LocalVfs(destRoot), out, limits)

    private fun assertNothingLeft() {
        assertEquals(emptyList(), destRoot.list()!!.toList())
        assertEquals(setOf("zips", "dest"), tmp.root.list()!!.toSet())
    }

    @Test
    fun extractsFilesAndFolders() {
        val r = extract(zip("empty/" to null, "a/b/c.txt" to "hi".toByteArray(), "top.bin" to byteArrayOf(1, 2, 3)))
        assertEquals(ExtractResult(files = 2, folders = 3, bytes = 5), r)
        assertTrue(File(destRoot, "out/empty").isDirectory)
        assertEquals("hi", File(destRoot, "out/a/b/c.txt").readText())
        assertContentEquals(byteArrayOf(1, 2, 3), File(destRoot, "out/top.bin").readBytes())
    }

    @Test
    fun refusesEveryZipSlipFormAndCreatesNothing() {
        val bad = listOf(
            "../evil", "/abs", "a/../../b", "a\\..\\b", "..\\evil", "\\\\server\\share\\x", "./x", "a/./b",
            "a//b", "a/b//", "", "/", "..", "a/\u0000b",
        )
        for (name in bad) {
            val z = zip("ok.txt" to byteArrayOf(1), name to byteArrayOf(2))
            assertFailsWith<UnsafeZipException>("\"$name\"") { extract(z) }
            assertNothingLeft()
        }
    }

    @Test
    fun driveLetterIsAPlainFolderNameBecauseRelPathAcceptsIt() {
        assertNotNull(RelPath.parseOrNull("C:/x"))
        val r = extract(zip("C:/x" to byteArrayOf(1), "C:\\y" to byteArrayOf(2)))
        assertEquals(ExtractResult(files = 2, folders = 1, bytes = 2), r)
        assertContentEquals(byteArrayOf(1), File(destRoot, "out/C:/x").readBytes())
        assertContentEquals(byteArrayOf(2), File(destRoot, "out/C:/y").readBytes())
    }

    @Test
    fun refusesNamesThatCollideIgnoringCase() {
        val pairs = listOf(
            "Save.dat" to "save.DAT",
            "Dir/a" to "dir/b",
            "Dir/" to "dir/x",
            "a" to "a/b",
            "a/b" to "a",
            "Straße/x" to "STRASSE/y",
        )
        for ((first, second) in pairs) {
            val z = zip(first to byteArrayOf(1), second to byteArrayOf(2))
            assertFailsWith<UnsafeZipException>("$first + $second") { extract(z) }
            assertNothingLeft()
        }
    }

    @Test
    fun refusesDuplicateNames() {
        // java.util.zip won't write a duplicate, so write two names and make them equal afterwards.
        val twice = zip("dup-A" to byteArrayOf(1), "dup-B" to byteArrayOf(2))
            .also { ZipFixtures.replaceAll(it, "dup-B".toByteArray(), "dup-A".toByteArray()) }
        assertFailsWith<UnsafeZipException> { extract(twice) }
        assertNothingLeft()

        val names = ZipNames()
        names.claim("x")
        assertFailsWith<UnsafeZipException> { names.claim("x") }
        names.claim("d/")
        names.claim("d\\") // a folder may be named again
        assertEquals(1, names.folders)
    }

    @Test(timeout = 60_000)
    fun refusesHostileNamesWithoutExhaustingMemory() {
        fun refusal(zip: File, limits: ZipLimits = ZipLimits()) =
            assertFailsWith<UnsafeZipException> { extract(zip, limits) }.message!!

        // One 64 KiB name, 32,767 folders deep: keeping every parent path as its own string needs gigabytes.
        assertTrue("longer than Android allows" in refusal(zip("a/".repeat(32_767) + "f" to byteArrayOf(1))))
        // Each name fits Android's 4096-character path limit, but together they nest 60,000 folders.
        val deep = zip(*Array(30) { "x$it/" + "a/".repeat(2_000) + "f" to byteArrayOf(1) })
        assertTrue("more than 50000 files and folders" in refusal(deep))
        // No file system keeps a name segment longer than 255 characters.
        assertTrue("longer than Android allows" in refusal(zip("x".repeat(256) to byteArrayOf(1))))
        assertNothingLeft()
        assertEquals(1, SafeZip.extract(zip("x".repeat(255) to byteArrayOf(1)), MemoryVfs(), RelPath.ROOT).files)

        // Folders implied by deeper names count against the cap.
        val nested = zip("a/".repeat(10) + "f" to byteArrayOf(1))
        assertTrue("more than 10 files and folders" in refusal(nested, ZipLimits(maxEntries = 10)))
        assertNothingLeft()
        assertEquals(ExtractResult(files = 1, folders = 10, bytes = 1), extract(nested, ZipLimits(maxEntries = 11)))
    }

    @Test
    fun explainsPasswordProtectedAndUnsupportedCompression() {
        val locked = zip("save.bin" to byteArrayOf(1, 2, 3)).also(ZipFixtures::markEncrypted)
        assertTrue("password" in assertFailsWith<UnsafeZipException> { extract(locked) }.message!!)
        val bzip2 = zip("save.bin" to byteArrayOf(1, 2, 3)).also { ZipFixtures.setMethod(it, 12) }
        assertTrue("deflate" in assertFailsWith<UnsafeZipException> { extract(bzip2) }.message!!)
        assertNothingLeft()
    }

    @Test
    fun neverExtractsThroughASymlink() {
        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(destRoot, "out").toPath(), outside.toPath())
        val z = zip("x.sav" to byteArrayOf(1))
        assertFailsWith<IllegalArgumentException> { extract(z) }
        assertFailsWith<VfsException> { SafeZip.extract(z, LocalVfs(destRoot), RelPath.of("out/sub")) }
        assertEquals(emptyList(), outside.list()!!.toList())
        assertTrue(Files.isSymbolicLink(File(destRoot, "out").toPath()))
    }

    @Test
    fun capsTheNumberOfEntries() {
        val eleven = zip(*Array(11) { "f$it" to byteArrayOf(it.toByte()) })
        assertFailsWith<UnsafeZipException> { extract(eleven, ZipLimits(maxEntries = 10)) }
        assertNothingLeft()
        val ten = zip(*Array(10) { "f$it" to byteArrayOf(it.toByte()) })
        assertEquals(10, extract(ten, ZipLimits(maxEntries = 10)).files)
    }

    @Test
    fun zipBombStopsAtTheTotalCapAndLeavesNothing() {
        val bomb = zip("bomb.bin" to ByteArray(10 shl 20))
        assertTrue(bomb.length() < 100_000)
        assertFailsWith<UnsafeZipException> { extract(bomb, ZipLimits(maxTotalBytes = 1L shl 20)) }
        assertNothingLeft()
    }

    @Test
    fun countsRealBytesNotHeaderSizes() {
        val bomb = zip("bomb.bin" to ByteArray(10 shl 20))
        ZipFixtures.lieAboutSize(bomb, 100)
        File(destRoot, "out").mkdir() // an existing empty destDir stays, emptied
        assertFailsWith<UnsafeZipException> { extract(bomb, ZipLimits(maxEntryBytes = 1L shl 20)) }
        assertEquals(emptyList(), File(destRoot, "out").list()!!.toList())
    }

    @Test
    fun totalCapCountsAcrossEntriesAndRemovesEarlierFiles() {
        val z = zip("one.bin" to ByteArray(600_000), "two.bin" to ByteArray(600_000))
        assertFailsWith<UnsafeZipException> { extract(z, ZipLimits(maxTotalBytes = 1_000_000)) }
        assertNothingLeft()
    }

    @Test
    fun refusesDamagedOrNonZipInput() {
        val stored = ZipFixtures.stored(File(zips, "stored.zip"), "save.bin", "HELLO-SAVE-DATA".toByteArray())
        ZipFixtures.corrupt(stored, "SAVE-DATA".toByteArray())
        assertFailsWith<UnsafeZipException> { extract(stored) }
        assertNothingLeft()

        val text = File(zips, "notes.zip").apply { writeText("not a zip") }
        assertFailsWith<UnsafeZipException> { extract(text) }
        val empty = File(zips, "empty.zip").apply { writeBytes(ByteArray(0)) }
        assertFailsWith<UnsafeZipException> { extract(empty) }
        assertNothingLeft()

        // A bad local header: on the JDK the central directory still opens, so this fails mid-unpack, after "out" was made.
        val badLocal = zip("a.sav" to byteArrayOf(1), "b.sav" to byteArrayOf(2))
        ZipFixtures.corrupt(badLocal, byteArrayOf(0x50, 0x4b, 0x03, 0x04))
        assertFailsWith<UnsafeZipException> { extract(badLocal) }
        assertNothingLeft()

        // Windows Explorer zips can carry names in an OEM code page: refused, never guessed.
        val cp437 = zip("caf\u00e9.sav" to byteArrayOf(1))
        ZipFixtures.replaceAll(cp437, "\u00e9".toByteArray(), byteArrayOf(0x82.toByte(), 0x20))
        assertFailsWith<UnsafeZipException> { extract(cp437) }
        assertNothingLeft()
    }

    @Test
    fun destDirMustBeMissingOrEmpty() {
        val old = File(destRoot, "out/old.sav").apply { parentFile.mkdirs(); writeText("keep") }
        assertFailsWith<IllegalArgumentException> { extract(zip("new.sav" to byteArrayOf(1))) }
        assertEquals("keep", old.readText())
        assertEquals(listOf("old.sav"), File(destRoot, "out").list()!!.toList())
    }

    @Test
    fun readsZip64ArchiveWithMoreThan65535Entries() {
        val count = 65_600
        val big = File(zips, "big.zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(big))).use { zos ->
            for (i in 0 until count) {
                zos.putNextEntry(ZipEntry("d${i / 1000}/f$i"))
                zos.write(i.toString().toByteArray())
                zos.closeEntry()
            }
        }
        assertTrue(ZipFixtures.hasZip64End(big))

        val mem = MemoryVfs()
        val r = SafeZip.extract(big, mem, RelPath.of("x"), ZipLimits(maxEntries = 70_000))
        assertEquals(count, r.files)
        assertEquals(66, r.folders)
        assertEquals((0 until count).sumOf { it.toString().length.toLong() }, r.bytes)
        assertContentEquals("65599".toByteArray(), mem.files[RelPath.of("x/d65/f65599")])
        assertContentEquals("0".toByteArray(), mem.files[RelPath.of("x/d0/f0")])

        // The default cap (50,000 entries) refuses the same archive and leaves the double as it was.
        val fresh = MemoryVfs()
        assertFailsWith<UnsafeZipException> { SafeZip.extract(big, fresh, RelPath.of("x")) }
        assertEquals(setOf(RelPath.ROOT), fresh.dirs)
        assertTrue(fresh.files.isEmpty())
    }

    @Test
    fun readsSizesThatLiveOnlyInAZip64ExtraField() {
        val name = "drive-C/Users/me/AppData/Roaming/Game/save.sl2"
        val data = ByteArray(5000) { (it % 251).toByte() }
        val z = ZipFixtures.zip64Extra(File(zips, "ludusavi.zip"), name, data)
        val r = extract(z)
        assertEquals(ExtractResult(files = 1, folders = 6, bytes = 5000), r)
        assertContentEquals(data, File(destRoot, "out/$name").readBytes())
        assertEquals(emptyList(), ZipVerifier.verify(z, mapOf(name to 5000L)))
    }

    @Test
    fun cleanupOnFailureAlsoWorksOnAnotherVfs() {
        val z = zip("a/one.bin" to ByteArray(10), "b/two.bin" to ByteArray(2000))
        val mem = MemoryVfs()
        assertFailsWith<UnsafeZipException> { SafeZip.extract(z, mem, RelPath.of("p/q"), ZipLimits(maxEntryBytes = 1000)) }
        assertTrue(mem.files.isEmpty())
        assertEquals(setOf(RelPath.ROOT, RelPath.of("p")), mem.dirs) // only destDir itself and below are removed
    }
}
