package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.exists
import dev.saveswap.core.fs.isDirectory
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.zip.ZipFixtures
import dev.saveswap.core.zip.ZipLimits
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var picks: File
    private lateinit var from: LocalVfs
    private lateinit var cache: File
    private lateinit var stager: Stager

    @Before
    fun setUp() {
        picks = tmp.newFolder("picks")
        from = LocalVfs(picks)
        cache = File(tmp.root, "cache") // created by the first stage()
        stager = Stager(cache)
    }

    private fun p(s: String) = RelPath.of(s)
    private fun file(rel: String, data: ByteArray) = File(picks, rel).apply { parentFile.mkdirs(); writeBytes(data) }
    private fun zip(name: String, vararg entries: Pair<String, ByteArray?>) = ZipFixtures.zip(File(picks, name), *entries)
    private fun cacheLeft() = cache.list().orEmpty().toList()

    @Test
    fun stagesAFolderAsItIsAndCloseDeletesIt() {
        file("Pick/a.bin", byteArrayOf(1, 2))
        file("Pick/sub/b.bin", byteArrayOf(3))
        File(picks, "Pick/empty").mkdirs()
        stager.stage(from, p("Pick"), "Pick (USB)").use { staged ->
            val s = staged.source
            assertEquals("Pick (USB)", s.displayName)
            assertEquals(p("Pick"), s.root)
            assertContentEquals(byteArrayOf(1, 2), s.vfs.readBytes(p("Pick/a.bin")))
            assertContentEquals(byteArrayOf(3), s.vfs.readBytes(p("Pick/sub/b.bin")))
            assertTrue(s.vfs.isDirectory(p("Pick/empty")))
            assertEquals(1, cacheLeft().size)
        }
        assertEquals(emptyList(), cacheLeft())
        assertTrue(File(picks, "Pick/a.bin").exists()) // the pick itself is never touched
    }

    @Test
    fun stagesAFileUnderItsOwnNameAndAPickedTreeUnderASafeDisplayName() {
        file("Pokemon - Platinum (USA).sav", byteArrayOf(7, 7))
        stager.stage(from, p("Pokemon - Platinum (USA).sav"), "Pokemon - Platinum (USA).sav").use {
            assertEquals(p("Pokemon - Platinum (USA).sav"), it.source.root)
            assertContentEquals(byteArrayOf(7, 7), it.source.vfs.readBytes(it.source.root))
        }
        // A picked tree is the Vfs root, so its copy is named after the display name, made safe.
        stager.stage(from, RelPath.ROOT, "PC saves/0\\1").use {
            assertEquals(p("PC saves_0_1"), it.source.root)
            assertEquals("PC saves/0\\1", it.source.displayName)
            assertContentEquals(byteArrayOf(7, 7), it.source.vfs.readBytes(p("PC saves_0_1/Pokemon - Platinum (USA).sav")))
        }
        stager.stage(from, RelPath.ROOT, "..").use { assertEquals(p("picked"), it.source.root) }
        assertFailsWith<ConvertException> { stager.stage(from, p("missing.sav"), "missing.sav") }
        assertEquals(emptyList(), cacheLeft())
    }

    @Test
    fun aZipHoldingOneFolderStagesAsThatFolder() {
        zip("save.zip", "0100F2C0115B6000/" to null, "0100F2C0115B6000/a.bin" to byteArrayOf(1), "0100F2C0115B6000/sub/b.bin" to byteArrayOf(2))
        stager.stage(from, p("save.zip"), "save.zip").use { staged ->
            val s = staged.source
            assertEquals(p("save/0100F2C0115B6000"), s.root)
            assertContentEquals(byteArrayOf(2), s.vfs.readBytes(p("save/0100F2C0115B6000/sub/b.bin")))
            assertFalse(s.vfs.exists(p("save.zip"))) // the copied zip is gone once unpacked
            assertEquals("save.zip", s.displayName)
        }
    }

    @Test
    fun aFlatZipStagesAsItsOwnFolder() {
        zip("Flat.ZIP", "a.bin" to byteArrayOf(1), "b.bin" to byteArrayOf(2))
        stager.stage(from, p("Flat.ZIP"), "Flat.ZIP").use { staged ->
            assertEquals(p("Flat"), staged.source.root)
            assertContentEquals(byteArrayOf(2), staged.source.vfs.readBytes(p("Flat/b.bin")))
        }
        // One folder plus a file is not "one folder and nothing else".
        zip("mixed.zip", "dir/x" to byteArrayOf(1), "readme.txt" to byteArrayOf(2))
        stager.stage(from, p("mixed.zip"), "mixed.zip").use { assertEquals(p("mixed"), it.source.root) }
    }

    @Test
    fun aZipSlipZipIsRefusedAndNothingIsLeft() {
        zip("evil.zip", "ok.bin" to byteArrayOf(1), "../evil.bin" to byteArrayOf(2))
        val e = assertFailsWith<ConvertException> { stager.stage(from, p("evil.zip"), "evil.zip") }
        assertTrue("evil.zip" in e.message!!, e.message)
        assertEquals(emptyList(), cacheLeft())
        assertFalse(File(cache, "evil.bin").exists())
        assertFalse(File(tmp.root, "evil.bin").exists())
    }

    @Test
    fun aFakeOrBrokenZipIsRefused() {
        file("fake.zip", "not a zip at all".toByteArray())
        val e = assertFailsWith<ConvertException> { stager.stage(from, p("fake.zip"), "fake.zip") }
        assertTrue("damaged or not a zip" in e.message!!, e.message)
        file("tiny.zip", byteArrayOf(0x50, 0x4B))
        assertFailsWith<ConvertException> { stager.stage(from, p("tiny.zip"), "tiny.zip") }
        file("broken.zip", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3)) // right signature, no archive behind it
        assertFailsWith<ConvertException> { stager.stage(from, p("broken.zip"), "broken.zip") }
        assertEquals(emptyList(), cacheLeft())
    }

    @Test
    fun sevenZipAndRarAreRefused() {
        file("a.7z", byteArrayOf(1))
        file("b.RAR", byteArrayOf(1))
        for (name in listOf("a.7z", "b.RAR")) {
            val e = assertFailsWith<ConvertException> { stager.stage(from, p(name), name) }
            assertTrue("SaveSwap opens .zip files; extract it first" in e.message!!, e.message)
        }
        assertEquals(emptyList(), cacheLeft())
    }

    @Test
    fun linksAndSpecialFilesAreRefused() {
        file("Pick/a.bin", byteArrayOf(1))
        Files.createSymbolicLink(File(picks, "Pick/link").toPath(), tmp.newFolder("outside").toPath())
        assertFailsWith<ConvertException> { stager.stage(from, p("Pick"), "Pick") }
        assertFailsWith<ConvertException> { stager.stage(from, p("Pick/link"), "link") }
        assertEquals(emptyList(), cacheLeft())
    }

    @Test
    fun capsCountTheBytesCopiedNotTheSizesListed() {
        file("Pick/a.bin", ByteArray(300))
        file("Pick/b.bin", ByteArray(300))
        val lying = FlakyVfs(from, listedSize = { 0L })
        assertFailsWith<ConvertException> { stager.stage(lying, p("Pick"), "Pick", ZipLimits(maxTotalBytes = 500)) }
        assertFailsWith<ConvertException> { stager.stage(lying, p("Pick/a.bin"), "a.bin", ZipLimits(maxEntryBytes = 299)) }
        assertFailsWith<ConvertException> { stager.stage(lying, p("Pick"), "Pick", ZipLimits(maxEntries = 1)) }
        stager.stage(lying, p("Pick"), "Pick", ZipLimits(maxEntries = 2, maxTotalBytes = 600, maxEntryBytes = 300)).close()
        // What a zip unpacks to is capped as well.
        zip("big.zip", "x.bin" to ByteArray(10_000))
        assertFailsWith<ConvertException> { stager.stage(from, p("big.zip"), "big.zip", ZipLimits(maxTotalBytes = 5_000)) }
        assertEquals(emptyList(), cacheLeft())
    }

    @Test
    fun aCacheThatCantBeMadeIsARefusalLikeAnyOther() {
        file("a.sav", byteArrayOf(1))
        val blocked = Stager(File(tmp.newFile("not-a-folder"), "cache"))
        assertFailsWith<ConvertException> { blocked.stage(from, p("a.sav"), "a.sav") }
    }

    @Test
    fun everyCallGetsItsOwnFolder() {
        file("a.sav", byteArrayOf(1))
        val one = stager.stage(from, p("a.sav"), "a.sav")
        val two = stager.stage(from, p("a.sav"), "a.sav")
        assertEquals(2, cacheLeft().size)
        one.close()
        assertContentEquals(byteArrayOf(1), two.source.vfs.readBytes(p("a.sav")))
        two.close()
        two.close()
        assertEquals(emptyList(), cacheLeft())
    }
}
