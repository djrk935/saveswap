package dev.saveswap.core.zip

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.walkFiles
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.util.Hashes
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZipWriterTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var src: LocalVfs
    private val save = RelPath.of("save")
    private val big = Random(7).nextBytes(300_000)

    /** save/{a.bin, empty/, sub/b.txt, sub/deeper/c.dat, zero, link -> outside} */
    @Before
    fun setUp() {
        val root = tmp.newFolder("src")
        File(root, "save/sub/deeper").mkdirs()
        File(root, "save/empty").mkdirs()
        File(root, "save/a.bin").writeBytes(big)
        File(root, "save/sub/b.txt").writeText("hello")
        File(root, "save/sub/deeper/c.dat").writeBytes(byteArrayOf(1, 2, 3))
        File(root, "save/zero").writeBytes(ByteArray(0))
        val outside = tmp.newFolder("outside").also { File(it, "secret").writeText("not mine") }
        Files.createSymbolicLink(File(root, "save/link").toPath(), outside.toPath())
        src = LocalVfs(root)
    }

    private fun backup(root: RelPath = save, prefix: String = ""): Pair<File, Map<String, Long>> {
        val file = File(tmp.root, "backup-${System.nanoTime()}.zip")
        val sizes = ZipWriter(FileOutputStream(file)).use { it.writeTree(src, root, prefix) }
        return file to sizes
    }

    @Test
    fun roundTripKeepsBytesHashesAndEmptyFolders() {
        val (zip, sizes) = backup()
        assertEquals(
            mapOf(
                "a.bin" to 300_000L, "empty/" to 0L, "sub/" to 0L, "sub/b.txt" to 5L,
                "sub/deeper/" to 0L, "sub/deeper/c.dat" to 3L, "zero" to 0L,
            ),
            sizes,
        )
        assertEquals(emptyList(), ZipVerifier.verify(zip, sizes))

        val dest = LocalVfs(tmp.newFolder("dest"))
        val restored = RelPath.of("restored")
        assertEquals(ExtractResult(files = 4, folders = 3, bytes = 300_008), SafeZip.extract(zip, dest, restored))
        val originals = src.walkFiles(save).toList()
        assertEquals(4, originals.size)
        for (file in originals) {
            val copy = restored.resolve(file.path.relativeTo(save))
            assertContentEquals(src.readBytes(file.path), dest.readBytes(copy))
            assertEquals(
                src.openRead(file.path).use { Hashes.sha256(it) },
                dest.openRead(copy).use { Hashes.sha256(it) },
            )
        }
        assertTrue(File(tmp.root, "dest/restored/empty").isDirectory)
        assertFalse(File(tmp.root, "dest/restored/link").exists())
    }

    @Test
    fun fileRootAndPrefix() {
        assertEquals(mapOf("a.bin" to 300_000L), backup(save.child("a.bin")).second)
        assertEquals(mapOf("unit/c.dat" to 3L), backup(RelPath.of("save/sub/deeper/c.dat"), "unit/").second)

        val (zip, sizes) = backup(save.child("sub"), prefix = "unit")
        assertEquals(
            mapOf("unit/" to 0L, "unit/b.txt" to 5L, "unit/deeper/" to 0L, "unit/deeper/c.dat" to 3L),
            sizes,
        )
        ZipFile(zip).use { zf -> assertEquals(sizes.keys, zf.entries().toList().map { it.name }.toSet()) }
        assertEquals(emptyList(), ZipVerifier.verify(zip, sizes))
    }

    @Test
    fun refusesSymlinkOrMissingRoot() {
        assertFailsWith<VfsException> { backup(save.child("link")) }
        assertFailsWith<VfsException> { backup(save.child("missing")) }
    }

    @Test
    fun verifyReportsMissingEntriesWrongSizesAndDamage() {
        val (zip, sizes) = backup()
        val problems = ZipVerifier.verify(zip, sizes + ("missing.bin" to 1L) + ("a.bin" to 299_999L))
        assertEquals(2, problems.size, problems.toString())
        assertTrue(problems.any { "missing.bin" in it }, problems.toString())
        assertTrue(problems.any { "a.bin" in it }, problems.toString())
        // A folder entry doesn't count as a file of the same name.
        assertEquals(1, ZipVerifier.verify(zip, mapOf("empty" to 0L)).size)

        val stored = ZipFixtures.stored(File(tmp.root, "stored.zip"), "save.bin", "HELLO-SAVE-DATA".toByteArray())
        assertEquals(emptyList(), ZipVerifier.verify(stored, mapOf("save.bin" to 15L)))
        ZipFixtures.corrupt(stored, "SAVE-DATA".toByteArray())
        val damaged = ZipVerifier.verify(stored, mapOf("save.bin" to 15L))
        assertEquals(1, damaged.size, damaged.toString())
        assertTrue("save.bin" in damaged[0], damaged.toString())

        // A header that lies about the size is caught even though the data and its CRC are intact.
        val lying = ZipFixtures.zip(File(tmp.root, "lying.zip"), "x.bin" to "hello".toByteArray())
        ZipFixtures.lieAboutSize(lying, 4)
        val lies = ZipVerifier.verify(lying, mapOf("x.bin" to 4L))
        assertEquals(1, lies.size, lies.toString())
        assertTrue("x.bin" in lies[0], lies.toString())

        val notZip = File(tmp.root, "x.zip").apply { writeText("nope") }
        assertEquals(1, ZipVerifier.verify(notZip, mapOf("a" to 1L)).size)
        assertEquals(1, ZipVerifier.verify(File(tmp.root, "absent.zip"), emptyMap()).size)
    }

    @Test
    fun writesOnlyNamesSafeZipAccepts() {
        ZipWriter(ByteArrayOutputStream()).use { w ->
            for (bad in listOf("../x", "/abs", "a//b", "", "a/")) {
                assertFailsWith<UnsafeZipException>("\"$bad\"") { w.addBytes(bad, byteArrayOf(1)) }
            }
            w.addBytes("Save.dat", byteArrayOf(1))
            assertFailsWith<UnsafeZipException> { w.addBytes("save.dat", byteArrayOf(2)) }
            assertFailsWith<UnsafeZipException> { w.addDirectory("SAVE.DAT") }
            w.addDirectory("folder")
            assertFailsWith<UnsafeZipException> { w.addFile("FOLDER", src, save.child("zero")) }
        }

        // A case-sensitive source with names that would merge on Android shared storage can't be backed up.
        val mem = MemoryVfs().apply {
            mkdirs(RelPath.of("u"))
            writeBytes(RelPath.of("u/A.sav"), byteArrayOf(1))
            writeBytes(RelPath.of("u/a.sav"), byteArrayOf(2))
        }
        assertFailsWith<UnsafeZipException> { ZipWriter(ByteArrayOutputStream()).use { it.writeTree(mem, RelPath.of("u")) } }
    }

    @Test
    fun refusesAFileThatReadsBackShorterThanListed() {
        // A provider or Shizuku pipe that dies mid-read just ends the stream early: that must not pass as a full backup.
        val mem = MemoryVfs().apply {
            mkdirs(RelPath.of("u"))
            writeBytes(RelPath.of("u/s.sav"), ByteArray(100) { it.toByte() })
        }
        val cutShort = object : Vfs by mem {
            override fun openRead(path: RelPath): InputStream = ByteArrayInputStream(mem.files.getValue(path).copyOf(60))
        }
        assertFailsWith<VfsException> { ZipWriter(ByteArrayOutputStream()).use { it.writeTree(cutShort, RelPath.of("u")) } }
        assertFailsWith<VfsException> { ZipWriter(ByteArrayOutputStream()).use { it.writeTree(cutShort, RelPath.of("u/s.sav")) } }
        assertFailsWith<VfsException> { ZipWriter(ByteArrayOutputStream()).use { it.addFile("s.sav", cutShort, RelPath.of("u/s.sav")) } }
    }

    @Test
    fun addBytesAndAddFileRoundTrip() {
        val file = File(tmp.root, "manual.zip")
        val size = ZipWriter(FileOutputStream(file)).use { w ->
            w.addBytes("notes/readme.txt", "hi".toByteArray())
            w.addDirectory("notes/empty/")
            w.addFile("a.bin", src, save.child("a.bin"))
        }
        assertEquals(300_000L, size)
        val expected = mapOf("notes/readme.txt" to 2L, "notes/empty/" to 0L, "a.bin" to 300_000L)
        assertEquals(emptyList(), ZipVerifier.verify(file, expected))
        val mem = MemoryVfs()
        assertEquals(ExtractResult(files = 2, folders = 2, bytes = 300_002), SafeZip.extract(file, mem, RelPath.ROOT))
        assertContentEquals(big, mem.files[RelPath.of("a.bin")])
        assertTrue(RelPath.of("notes/empty") in mem.dirs)
    }
}
