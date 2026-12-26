package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.ParseFixtures
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DolphinWiiDataConverterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }
    private val wii = DolphinWiiDataConverter()
    private val unit = "Wii/title/00010000/524d4745/data"
    private val key = "00010000524D4745"
    private val saveFiles = listOf("GameData.bin", "banner.bin", "sub/extra.bin")

    private fun p(s: String) = RelPath.of(s)

    private fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        p(path).parent?.takeIf { !it.isRoot }?.let(vfs::mkdirs)
        vfs.writeBytes(p(path), bytes)
    }

    /** A Wii save's data folder as Dolphin on the PC keeps it. */
    private fun pcData(at: String, name: String = "Super Mario Galaxy") {
        put(src, "$at/banner.bin", ParseFixtures.wiiBanner(name))
        put(src, "$at/GameData.bin", "progress".toByteArray())
        put(src, "$at/sub/extra.bin", "extra".toByteArray())
    }

    private fun pick(path: String) = Source(src, p(path), p(path).name)

    private fun thorSave(): Target {
        put(dst, "$unit/banner.bin", ParseFixtures.wiiBanner("Super Mario Galaxy"))
        put(dst, "$unit/GameData.bin", "old".toByteArray())
        put(dst, "$unit/stale.bin", "stale".toByteArray())
        return Target(dst, "dolphin", UnitKind.FOLDER, p(unit), exists = true, gameKey = key)
    }

    private fun files(): List<String> =
        Plans.sourceTree(Source(dst, p(unit), "unit")).let { t -> t.files.map { t.relative(it).value }.sorted() }

    private fun text(path: String) = String(dst.readBytes(p("$unit/$path")), Charsets.UTF_8)

    @Test
    fun aDataFolderReplacesTheSave() {
        pcData("data")
        val d = assertNotNull(wii.detect(pick("data")))
        assertEquals(ConverterIds.WII_DATA, d.converterId)
        assertNull(d.gameKey)
        assertEquals(3, d.fileCount)
        assertTrue(d.summary.startsWith("Wii save for Super Mario Galaxy, 3 files, "), d.summary)

        val plan = wii.plan(pick("data"), thorSave())
        assertTrue(plan.warnings.isEmpty(), plan.warnings.toString())
        assertFalse(plan.needsSecondConfirm)
        assertEquals(listOf("$unit/stale.bin"), plan.deletes.map { it.value })
        plan.applyForTest()
        assertEquals(saveFiles, files())
        assertEquals("progress", text("GameData.bin"))
        assertEquals("extra", text("sub/extra.bin"))
    }

    @Test
    fun theHexFolderNamesTheGame() {
        pcData("524d4745/data")
        put(src, "524d4745/content/title.tmd", "not a save".toByteArray())
        val d = assertNotNull(wii.detect(pick("524d4745")))
        assertEquals(key, d.gameKey)
        assertEquals(3, d.fileCount)
        wii.plan(pick("524d4745"), thorSave()).applyForTest()
        assertEquals(saveFiles, files())
    }

    @Test
    fun findsTheOneSaveInACopiedNand() {
        pcData("Wii/title/00010000/524d4745/data")
        put(src, "Wii/title/00010000/524d4745/content/title.tmd", "not a save".toByteArray())
        put(src, "Wii/shared2/sys/SYSCONF", "settings".toByteArray())
        assertEquals(key, assertNotNull(wii.detect(pick("Wii"))).gameKey)
        assertEquals(key, assertNotNull(wii.detect(pick("Wii/title/00010000"))).gameKey)
        wii.plan(pick("Wii"), thorSave()).applyForTest()
        assertEquals(saveFiles, files())
    }

    @Test
    fun aFolderNamedDataHoldingACopiedNandTakesTheSaveInside() {
        // e.g. data.zip holding Wii/ and GC/: the folder is named "data" but isn't a save's data folder.
        pcData("data/Wii/title/00010000/524d4745/data")
        put(src, "data/GC/USA/Card A/01-GALE-x.gci", "gc".toByteArray())
        val d = assertNotNull(wii.detect(pick("data")))
        assertEquals(key, d.gameKey)
        assertEquals(3, d.fileCount)
        wii.plan(pick("data"), thorSave()).applyForTest()
        assertEquals(saveFiles, files())
        assertEquals("progress", text("GameData.bin"))
    }

    @Test
    fun aDataFolderWithoutBannerIsStillTakenWhole() {
        put(src, "data/GameData.bin", "progress".toByteArray())
        put(src, "data/sub/extra.bin", "extra".toByteArray())
        val d = assertNotNull(wii.detect(pick("data")))
        assertEquals("Wii save, 2 files, 13 bytes", d.summary)
        wii.plan(pick("data"), thorSave()).applyForTest()
        assertEquals(listOf("GameData.bin", "sub/extra.bin"), files())
    }

    @Test
    fun severalGamesAreRefused() {
        pcData("title/00010000/524d4745/data")
        pcData("title/00010000/53534245/data", "Super Smash Bros. Brawl")
        assertNull(wii.detect(pick("title")))
        val e = assertFailsWith<ConvertException> { wii.plan(pick("title"), thorSave()) }
        assertTrue("2 Wii games" in e.message!!, e.message)
    }

    @Test
    fun theFilesOfADataFolderAreAddedAsOne() {
        pcData("galaxy (zip)")
        val d = assertNotNull(wii.detect(pick("galaxy (zip)")))
        assertNull(d.gameKey)
        val plan = wii.plan(pick("galaxy (zip)"), Target(dst, "dolphin", UnitKind.FOLDER, p(unit), exists = false, gameKey = key))
        assertEquals(
            listOf("Wii", "Wii/title", "Wii/title/00010000", "Wii/title/00010000/524d4745", unit, "$unit/sub"),
            plan.mkdirs.map { it.value },
        )
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertEquals(saveFiles, files())
    }

    @Test
    fun anotherGameNeedsASecondConfirm() {
        pcData("53534245/data", "Super Smash Bros. Brawl")
        val plan = wii.plan(pick("53534245"), thorSave())
        assertEquals(listOf("This save is for 0001000053534245, but you picked 00010000524D4745."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun refusesWhatIsNotAWiiSave() {
        put(src, "banner.bin", ParseFixtures.wiiBanner("Mario"))
        put(src, "random/notes.txt", "x".toByteArray())
        src.mkdirs(p("empty/data"))
        src.mkdirs(p("hollow/524d4745/data"))
        val target = thorSave()
        for (path in listOf("banner.bin", "random", "empty/data", "hollow/524d4745", "missing")) {
            assertNull(wii.detect(pick(path)), path)
            assertFailsWith<ConvertException>(path) { wii.plan(pick(path), target) }
        }
    }

    @Test
    fun refusesFileAndCardTargets() {
        pcData("data")
        for (kind in listOf(UnitKind.FILE, UnitKind.CARD)) {
            val target = Target(dst, "dolphin", kind, p(unit), exists = false, gameKey = key)
            assertFailsWith<ConvertException>(kind.name) { wii.plan(pick("data"), target) }
        }
    }
}
