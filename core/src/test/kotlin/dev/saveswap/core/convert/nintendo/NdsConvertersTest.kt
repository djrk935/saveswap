package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.DesmumeFooter
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NdsConvertersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }
    private val raw = NdsRawConverter()
    private val drastic = NdsDrasticConverter()

    private fun p(s: String) = RelPath.of(s)

    private fun save(size: Int, seed: Int = size) = Random(seed).nextBytes(size)

    /** A DeSmuME .dsv: the raw save, then a footer with DeSmuME's own type value (not DraStic's 0). */
    private fun dsv(rawSave: ByteArray) = rawSave + DesmumeFooter.build(rawSave, 2)

    private fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        p(path).parent?.takeIf { !it.isRoot }?.let(vfs::mkdirs)
        vfs.writeBytes(p(path), bytes)
    }

    private fun pick(path: String, bytes: ByteArray): Source {
        put(src, path, bytes)
        return Source(src, p(path), p(path).name)
    }

    private fun pickFolder(path: String) = Source(src, p(path), p(path).name)

    private fun current(path: String, bytes: ByteArray, key: String?, options: Map<String, String> = emptyMap()): Target {
        put(dst, path, bytes)
        return Target(dst, "melonds", UnitKind.FILE, p(path), exists = true, gameKey = key, options = options)
    }

    private fun newUnit(path: String, key: String?, options: Map<String, String> = emptyMap()) =
        Target(dst, "drastic", UnitKind.FILE, p(path), exists = false, gameKey = key, options = options)

    private fun landed(path: String) = dst.readBytes(p(path))

    @Test
    fun rawSavIsCopiedWholeOverTheCurrentSave() {
        val bytes = save(8192)
        val source = pick("Pokemon Platinum.sav", bytes)
        val d = assertNotNull(raw.detect(source))
        assertEquals(ConverterIds.NDS_RAW, d.converterId)
        assertEquals("Pokemon Platinum", d.gameKey)
        assertEquals("DS save, 8 KB", d.summary)
        assertEquals(1, d.fileCount)
        assertEquals(8192L, d.totalBytes)

        val plan = raw.plan(source, current("ROMs/nds/Pokemon Platinum.sav", save(8192, seed = 1), "Pokemon Platinum"))
        assertTrue(plan.warnings.isEmpty())
        assertFalse(plan.needsSecondConfirm)
        assertTrue(plan.deletes.isEmpty() && plan.mkdirs.isEmpty())
        assertEquals(-1L, (plan.writes.single().content as Content.FromSource).length)
        plan.applyForTest()
        assertContentEquals(bytes, landed("ROMs/nds/Pokemon Platinum.sav"))
    }

    @Test
    fun dsvIsCutAtItsFooterByteExact() {
        val bytes = save(512 * 1024)
        val source = pick("Battery/Zelda.dsv", dsv(bytes))
        val d = assertNotNull(raw.detect(source))
        assertEquals("DeSmuME save, 512 KB", d.summary)
        assertEquals("Zelda", d.gameKey)
        assertEquals(512 * 1024 + 122L, d.totalBytes)

        val plan = raw.plan(source, current("Zelda.sav", save(512 * 1024, seed = 3), "Zelda"))
        val content = plan.writes.single().content as Content.FromSource
        assertEquals(0L, content.offset)
        assertEquals(512 * 1024L, content.length)
        plan.applyForTest()
        assertContentEquals(bytes, landed("Zelda.sav"))
    }

    @Test
    fun srmAsTheOnlyFileOfAPickedFolderAndAFooterOnASav() {
        val bytes = save(64 * 1024)
        pick("Mario Kart DS/Mario Kart DS.srm", bytes)
        val d = assertNotNull(raw.detect(pickFolder("Mario Kart DS")))
        assertEquals("Mario Kart DS", d.gameKey)
        assertEquals("RetroArch save, 64 KB", d.summary)
        raw.plan(pickFolder("Mario Kart DS"), current("ROMs/nds/Mario Kart DS.srm", save(64 * 1024, seed = 9), "Mario Kart DS"))
            .applyForTest()
        assertContentEquals(bytes, landed("ROMs/nds/Mario Kart DS.srm"))

        // A .dsv renamed to .sav still ends in DeSmuME's footer: it is cut too.
        raw.plan(pick("Kirby.sav", dsv(save(8192))), newUnit("Kirby.sav", "Kirby")).applyForTest()
        assertContentEquals(save(8192), landed("Kirby.sav"))
    }

    @Test
    fun addModeCreatesTheMissingFolders() {
        val bytes = save(8192)
        val plan = raw.plan(pick("Tetris DS.sav", bytes), newUnit("ROMs/nds/Tetris DS.sav", "Tetris DS"))
        assertEquals(listOf("ROMs", "ROMs/nds"), plan.mkdirs.map { it.value })
        assertTrue(plan.deletes.isEmpty())
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertContentEquals(bytes, landed("ROMs/nds/Tetris DS.sav"))
    }

    @Test
    fun anotherGameNeedsASecondConfirm() {
        val plan = raw.plan(pick("Mario.sav", save(8192)), current("Zelda.sav", save(8192, seed = 4), "Zelda"))
        assertEquals(listOf("This save is for Mario, but you picked Zelda."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        val sameIgnoringCase = raw.plan(pick("zelda (copy)/ZELDA.sav", save(8192)), current("Zelda.sav", save(8192, seed = 4), "Zelda"))
        assertTrue(sameIgnoringCase.warnings.isEmpty())
        assertFalse(sameIgnoringCase.needsSecondConfirm)
        val old = save(8192, seed = 4)
        val toDrastic = drastic.plan(pick("Mario.dsv", dsv(save(8192))), current("backup/Zelda.dsv", old + DesmumeFooter.build(old, 0), "Zelda"))
        assertEquals(listOf("This save is for Mario, but you picked Zelda."), toDrastic.warnings)
        assertTrue(toDrastic.needsSecondConfirm)
    }

    @Test
    fun linksAndSpecialFilesAreNeverRead() {
        put(src, "real/Game.sav", save(8192))
        Files.createSymbolicLink(File(tmp.root, "src/Link.sav").toPath(), File(tmp.root, "src/real/Game.sav").toPath())
        src.mkdirs(p("linkonly"))
        Files.createSymbolicLink(File(tmp.root, "src/linkonly/Game.sav").toPath(), File(tmp.root, "src/real/Game.sav").toPath())
        for (source in listOf(Source(src, p("Link.sav"), "Link.sav"), pickFolder("linkonly"))) {
            assertNull(raw.detect(source), source.displayName)
            assertNull(drastic.detect(source), source.displayName)
            assertFailsWith<ConvertException>(source.displayName) { raw.plan(source, newUnit("Game.sav", "Game")) }
        }
    }

    @Test
    fun oddOrChangedSizesNeedASecondConfirm() {
        val odd = raw.plan(pick("Odd.sav", save(1000)), newUnit("Odd.sav", null))
        assertTrue(odd.needsSecondConfirm)
        assertTrue("1,000 bytes" in odd.warnings.single(), odd.warnings.toString())
        assertNotNull(raw.detect(pick("Odd.sav", save(1000))), "an odd size is a warning, not a refusal")
        assertTrue(raw.plan(pick("Small.sav", save(256)), newUnit("Small.sav", null)).needsSecondConfirm)

        val changed = raw.plan(pick("Game.sav", save(8192)), current("Game.sav", save(512), "Game"))
        assertEquals(listOf("The picked save is 8,192 bytes, but the current one is 512 bytes."), changed.warnings)
        assertTrue(changed.needsSecondConfirm)
    }

    @Test
    fun refusesWhatIsNotOneUsableDsSave() {
        pick("two/a.sav", save(512))
        pick("two/b.sav", save(512))
        pick("nested/inner/a.sav", save(512))
        src.mkdirs(p("empty"))
        val cases = mapOf(
            "empty file" to pick("Empty.sav", ByteArray(0)),
            "footer around nothing" to pick("Nothing.dsv", DesmumeFooter.build(ByteArray(0), 0)),
            "dsv without footer" to pick("Broken.dsv", save(8192)),
            "unknown extension" to pick("Game.txt", save(8192)),
            "no\$gba save" to pick("Nocash.sav", "NocashGbaBackupMediaSavDataFile".toByteArray() + byteArrayOf(0x1A) + ByteArray(0x2000)),
            "two files" to pickFolder("two"),
            "a folder, not a file" to pickFolder("nested"),
            "empty folder" to pickFolder("empty"),
            "missing" to Source(src, p("gone.sav"), "gone.sav"),
        )
        val target = newUnit("Game.sav", "Game")
        for ((name, source) in cases) {
            assertNull(raw.detect(source), name)
            assertNull(drastic.detect(source), name)
            assertFailsWith<ConvertException>(name) { raw.plan(source, target) }
            assertFailsWith<ConvertException>(name) { drastic.plan(source, target) }
        }
    }

    @Test
    fun refusesSavesAbove16MiB() {
        src.mkdirs(RelPath.ROOT)
        RandomAccessFile(File(tmp.root, "src/Max.sav"), "rw").use { it.setLength(16L shl 20) }
        assertNotNull(raw.detect(Source(src, p("Max.sav"), "Max.sav")))
        for ((name, size) in listOf("OneOver.sav" to (16L shl 20) + 1, "Huge.sav" to (32L shl 20))) {
            RandomAccessFile(File(tmp.root, "src/$name"), "rw").use { it.setLength(size) }
            val source = Source(src, p(name), name)
            assertNull(raw.detect(source), name)
            val e = assertFailsWith<ConvertException>(name) { raw.plan(source, newUnit("Game.sav", null)) }
            // Exact sizes: rounded ones would read "16 MB; at most 16 MB".
            assertTrue(String.format(Locale.US, "%,d bytes", size) in e.message!! && "16,777,216 bytes" in e.message!!, e.message)
        }
    }

    @Test
    fun refusesFolderAndCardTargets() {
        val source = pick("Game.sav", save(8192))
        for (kind in listOf(UnitKind.FOLDER, UnitKind.CARD)) {
            val target = Target(dst, "melonds", kind, p("Game.sav"), exists = false, gameKey = "Game")
            assertFailsWith<ConvertException>(kind.name) { raw.plan(source, target) }
            assertFailsWith<ConvertException>(kind.name) { drastic.plan(source, target) }
        }
    }

    @Test
    fun drasticGetsTheRawSaveThenATypeZeroFooter() {
        val bytes = save(8192)
        val source = pick("Mario.sav", bytes)
        assertEquals(ConverterIds.NDS_DRASTIC, assertNotNull(drastic.detect(source)).converterId)
        val plan = drastic.plan(source, newUnit("backup/Mario.dsv", "Mario"))
        assertEquals(listOf("backup"), plan.mkdirs.map { it.value })
        val parts = (plan.writes.single().content as Content.Concat).parts
        val head = parts[0] as Content.FromSource
        assertEquals(0L, head.offset)
        assertEquals(8192L, head.length)
        assertEquals(DesmumeFooter.SIZE, (parts[1] as Content.Bytes).data.size)
        plan.applyForTest()
        val written = landed("backup/Mario.dsv")
        assertEquals(DesmumeFooter.Footer(8192, 8192, 0, 2, 8192), DesmumeFooter.parse(written))
        assertContentEquals(bytes, written.copyOf(DesmumeFooter.rawLength(written)!!))
    }

    @Test
    fun drasticRebuildsADesmumeFooterOrWritesTheRawForm() {
        val size = 512 * 1024
        val bytes = save(size)
        val source = pick("Zelda.dsv", dsv(bytes))
        val old = save(size, seed = 5)
        val plan = drastic.plan(source, current("backup/Zelda.dsv", old + DesmumeFooter.build(old, 0), "Zelda"))
        assertTrue(plan.warnings.isEmpty(), plan.warnings.toString())
        plan.applyForTest()
        val written = landed("backup/Zelda.dsv")
        assertEquals(size + DesmumeFooter.SIZE, written.size)
        assertEquals(DesmumeFooter.Footer(size, size, 0, 3, size), DesmumeFooter.parse(written))
        assertContentEquals(bytes, written.copyOf(size))

        val rawForm = mapOf("drastic.form" to "raw")
        val target = Target(dst, "drastic", UnitKind.FILE, p("backup/Zelda.dsv"), exists = true, gameKey = "Zelda", options = rawForm)
        val rawPlan = drastic.plan(source, target)
        assertEquals(size.toLong(), (rawPlan.writes.single().content as Content.FromSource).length)
        rawPlan.applyForTest()
        assertContentEquals(bytes, landed("backup/Zelda.dsv"))

        drastic.plan(pick("Raw.sav", bytes), newUnit("backup/Raw.dsv", "Raw", rawForm)).applyForTest()
        assertContentEquals(bytes, landed("backup/Raw.dsv"))
    }

    @Test
    fun drasticComparesSaveSizesWithoutFooters() {
        val sameRawSize = drastic.plan(pick("Game.sav", save(8192)), current("backup/Game.dsv", save(8192, seed = 2), "Game"))
        assertTrue(sameRawSize.warnings.isEmpty(), sameRawSize.warnings.toString())
        val old = save(8192, seed = 2)
        val bigger = drastic.plan(pick("Game.sav", save(65536)), current("backup/Game.dsv", old + DesmumeFooter.build(old, 0), "Game"))
        assertEquals(listOf("The picked save is 65,536 bytes, but the current one is 8,192 bytes."), bigger.warnings)
        assertTrue(bigger.needsSecondConfirm)
    }

    @Test
    fun registryHoldsEachOfThisPartsConvertersOnce() {
        assertEquals(
            listOf(
                ConverterIds.NDS_RAW, ConverterIds.NDS_DRASTIC, ConverterIds.WIIU_CEMU,
                ConverterIds.GC_GCI, ConverterIds.GC_RAW_CARD, ConverterIds.WII_DATA,
            ),
            DsWiiUDolphinConverters.all.map { it.id },
        )
    }
}
