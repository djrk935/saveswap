package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.ParseFixtures.psf
import dev.saveswap.core.parse.ParseFixtures.psfArray
import dev.saveswap.core.parse.ParseFixtures.psfString
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A PS3 save's PARAM.SFO as RPCS3 writes it (cellSaveData.cpp). */
private fun ps3Sfo(dir: String, category: String = "SD") = psf(
    psfArray("ACCOUNT_ID", "0000000000000000".toByteArray()),
    psfString("CATEGORY", category, 4),
    psfString("SAVEDATA_DIRECTORY", dir, 64),
    psfString("SUB_TITLE", "Chapter 3\nBoletaria", 128),
    psfString("TITLE", "Demon's Souls", 128),
)

/** A PSP save's PARAM.SFO as PPSSPP writes it (SavedataParam.cpp). */
private fun pspSfo(dir: String) = psf(
    psfString("CATEGORY", "MS", 4),
    psfArray("SAVEDATA_PARAMS", ByteArray(128) { it.toByte() }),
    psfString("SAVEDATA_DIRECTORY", dir, 64),
    psfString("SAVEDATA_TITLE", "Slot 1", 128),
    psfString("TITLE", "Lumines", 128),
)

class Ps3SavedataConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = Ps3SavedataConverter()
    private val save = "BLUS30443-SAVE00"
    private val unitPath = "config/dev_hdd0/home/00000001/savedata/$save"

    private fun pcSave(folder: String = save, dir: String = save, category: String = "SD") {
        box.put(box.src, "$folder/PARAM.SFO", ps3Sfo(dir, category))
        box.put(box.src, "$folder/PARAM.PFD", ByteArray(32) { 1 })
        box.put(box.src, "$folder/ICON0.PNG", ByteArray(300) { 2 })
        box.put(box.src, "$folder/USER.DAT", ByteArray(2000) { it.toByte() })
    }

    private fun unit(exists: Boolean = true, key: String? = save) = box.target(UnitKind.FOLDER, unitPath, exists, key)

    @Test
    fun aSaveFolderReplacesTheThorsCopyAndShowsItsTitles() {
        pcSave()
        box.put(box.thor, "$unitPath/USER.DAT", ByteArray(10))
        box.put(box.thor, "$unitPath/OLD.DAT", ByteArray(10))
        val found = assertNotNull(converter.detect(box.source(save)))
        assertEquals(ConverterIds.PS3_SAVEDATA, found.converterId)
        assertEquals("PS3 save Demon's Souls – Chapter 3 Boletaria, 4 files, 3 KB", found.summary)
        assertEquals(save, found.gameKey)
        assertEquals(4, found.fileCount)

        val plan = converter.plan(box.source(save), unit())
        assertEquals(emptyList(), plan.warnings)
        assertEquals(listOf(RelPath.of("$unitPath/OLD.DAT")), plan.deletes)
        plan.applyForTest()
        assertEquals(box.sourceFiles(save), box.files(unitPath))
    }

    @Test
    fun aFolderHoldingOneSaveIsAcceptedButNotSeveral() {
        pcSave(folder = "savedata/$save")
        box.put(box.src, "savedata/.backup_$save/PARAM.SFO", ps3Sfo(save)) // RPCS3's leftovers are skipped
        assertEquals(save, converter.detect(box.source("savedata"))?.gameKey)
        val plan = converter.plan(box.source("savedata"), unit(exists = false))
        assertEquals(
            listOf("config", "config/dev_hdd0", "config/dev_hdd0/home", "config/dev_hdd0/home/00000001", "config/dev_hdd0/home/00000001/savedata", unitPath),
            plan.mkdirs.map { it.value },
        )
        plan.applyForTest()
        assertEquals(box.sourceFiles("savedata/$save"), box.files(unitPath))

        pcSave(folder = "savedata/BLUS30443-SAVE01", dir = "BLUS30443-SAVE01")
        assertNull(converter.detect(box.source("savedata")))
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("savedata"), unit()) }
        assertTrue("2 saves (BLUS30443-SAVE00, BLUS30443-SAVE01)" in e.message!!, e.message)
    }

    @Test
    fun aRenamedFolderIsRefused() {
        pcSave(folder = "$save (copy)", dir = save)
        assertNull(converter.detect(box.source("$save (copy)")))
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("$save (copy)"), unit()) }
        assertTrue("\"$save (copy)\"" in e.message!! && "\"$save\"" in e.message!!, e.message)
    }

    @Test
    fun anotherGamesSaveWarnsAndOtherSavesOrFilesAreRefused() {
        pcSave()
        val plan = converter.plan(box.source(save), box.target(UnitKind.FOLDER, "x/BLES00932-SAVE", exists = false, key = "BLES00932-SAVE"))
        assertEquals(listOf("This save is for $save, but you picked BLES00932-SAVE."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)

        box.put(box.src, "ULUS10041DATA00/PARAM.SFO", pspSfo("ULUS10041DATA00"))
        val psp = assertFailsWith<ConvertException> { converter.plan(box.source("ULUS10041DATA00"), unit()) }
        assertEquals("\"ULUS10041DATA00\" is a PSP save, not a PS3 save", psp.message)

        box.put(box.src, "Broken/PARAM.SFO", byteArrayOf(0, 0x50, 0x53, 0x46, 1))
        assertNull(converter.detect(box.source("Broken")))
        assertFailsWith<ConvertException> { converter.plan(box.source("Broken"), unit()) }

        box.put(box.src, "Game/PARAM.SFO", psf(psfString("CATEGORY", "UG", 4), psfString("TITLE", "A game, not a save", 128)))
        val game = assertFailsWith<ConvertException> { converter.plan(box.source("Game"), unit()) }
        assertEquals("\"Game\" is not a PS3 save: its PARAM.SFO has category \"UG\"", game.message)

        box.put(box.src, "NoDir/PARAM.SFO", psf(psfString("CATEGORY", "SD", 4), psfString("TITLE", "Demon's Souls", 128)))
        val noDir = assertFailsWith<ConvertException> { converter.plan(box.source("NoDir"), unit()) }
        assertTrue("no save folder name" in noDir.message!!, noDir.message)

        box.put(box.src, "nothing/readme.txt", byteArrayOf(1))
        assertNull(converter.detect(box.source("nothing")))
        assertFailsWith<ConvertException> { converter.plan(box.source("nothing"), unit()) }
        assertFailsWith<ConvertException> {
            converter.plan(box.source(save), box.target(UnitKind.FILE, "x/save.dat", exists = false, key = null))
        }
    }
}

class PspSavedataConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = PspSavedataConverter()
    private val save = "ULUS10041DATA00"

    @Test
    fun aPpssppSaveIsCopiedByteForByteInReplaceAndAddMode() {
        box.put(box.src, "$save/PARAM.SFO", pspSfo(save))
        box.put(box.src, "$save/ICON0.PNG", ByteArray(500) { 3 })
        box.put(box.src, "$save/DATA.BIN", ByteArray(4000) { it.toByte() })
        val found = assertNotNull(converter.detect(box.source(save)))
        assertEquals(ConverterIds.PSP_SAVEDATA, found.converterId)
        assertEquals("PSP save Lumines – Slot 1, 3 files, 5 KB", found.summary)
        assertEquals(save, found.gameKey)

        val added = converter.plan(box.source(save), box.target(UnitKind.FOLDER, "PSP/SAVEDATA/$save", exists = false, key = save))
        added.applyForTest()
        assertEquals(box.sourceFiles(save), box.files("PSP/SAVEDATA/$save"))

        box.put(box.thor, "PSP/SAVEDATA/$save/EXTRA.BIN", byteArrayOf(1))
        val replaced = converter.plan(box.source(save), box.target(UnitKind.FOLDER, "PSP/SAVEDATA/$save", exists = true, key = save))
        assertEquals(listOf(RelPath.of("PSP/SAVEDATA/$save/EXTRA.BIN")), replaced.deletes)
        replaced.applyForTest()
        assertEquals(box.sourceFiles(save), box.files("PSP/SAVEDATA/$save"))
    }

    @Test
    fun aFolderHoldingOnePpssppSaveIsAcceptedAndAnotherGamesSaveWarns() {
        box.put(box.src, "SAVEDATA/$save/PARAM.SFO", pspSfo(save))
        box.put(box.src, "SAVEDATA/$save/DATA.BIN", ByteArray(700) { it.toByte() })
        assertEquals(save, converter.detect(box.source("SAVEDATA"))?.gameKey)
        val other = "ULUS10042DATA00"
        val plan = converter.plan(box.source("SAVEDATA"), box.target(UnitKind.FOLDER, "PSP/SAVEDATA/$other", exists = false, key = other))
        assertEquals(listOf("This save is for $save, but you picked $other."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        plan.applyForTest()
        assertEquals(box.sourceFiles("SAVEDATA/$save"), box.files("PSP/SAVEDATA/$other"))
    }

    @Test
    fun aPs3SaveOrARenamedFolderIsRefused() {
        box.put(box.src, "BLUS30443-SAVE00/PARAM.SFO", ps3Sfo("BLUS30443-SAVE00"))
        val target = box.target(UnitKind.FOLDER, "PSP/SAVEDATA/$save", exists = false, key = save)
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("BLUS30443-SAVE00"), target) }
        assertEquals("\"BLUS30443-SAVE00\" is a PS3 save, not a PSP save", e.message)

        box.put(box.src, "Renamed/PARAM.SFO", pspSfo(save))
        assertNull(converter.detect(box.source("Renamed")))
        assertFailsWith<ConvertException> { converter.plan(box.source("Renamed"), target) }
    }
}

class VitaSavedataConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = VitaSavedataConverter()
    private val save = "PCSE00082"
    private val unitPath = "ux0/user/00/savedata/$save"

    private fun pcSave(folder: String = save) {
        box.put(box.src, "$folder/sce_sys/param.sfo", ByteArray(64) { 5 })
        box.put(box.src, "$folder/sce_sys/sdslot.dat", ByteArray(1024) { 6 })
        box.put(box.src, "$folder/savedata0.bin", ByteArray(3000) { it.toByte() })
    }

    @Test
    fun aVita3kSaveFolderIsCopiedInReplaceAndAddMode() {
        pcSave()
        val found = assertNotNull(converter.detect(box.source(save)))
        assertEquals(ConverterIds.VITA_SAVEDATA, found.converterId)
        assertEquals("Vita save $save, 3 files, 4 KB", found.summary)
        assertEquals(save, found.gameKey)

        converter.plan(box.source(save), box.target(UnitKind.FOLDER, unitPath, exists = false, key = save)).applyForTest()
        assertEquals(box.sourceFiles(save), box.files(unitPath))

        box.put(box.thor, "$unitPath/stale.bin", byteArrayOf(1))
        val plan = converter.plan(box.source(save), box.target(UnitKind.FOLDER, unitPath, exists = true, key = save))
        assertEquals(listOf(RelPath.of("$unitPath/stale.bin")), plan.deletes)
        assertEquals(emptyList(), plan.warnings)
        plan.applyForTest()
        assertEquals(box.sourceFiles(save), box.files(unitPath))
    }

    @Test
    fun aFolderHoldingOneTitleFolderIsAcceptedButNotSeveralAndOtherGamesWarn() {
        pcSave("savedata/$save")
        assertEquals(save, converter.detect(box.source("savedata"))?.gameKey)
        val other = converter.plan(box.source("savedata"), box.target(UnitKind.FOLDER, "ux0/user/00/savedata/PCSB00245", exists = false, key = "PCSB00245"))
        assertEquals(listOf("This save is for $save, but you picked PCSB00245."), other.warnings)
        assertTrue(other.needsSecondConfirm)

        pcSave("savedata/PCSB00245")
        assertNull(converter.detect(box.source("savedata")))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source("savedata"), box.target(UnitKind.FOLDER, unitPath, exists = false, key = save))
        }
        assertTrue("2 saves (PCSB00245, $save)" in e.message!!, e.message)
    }

    @Test
    fun anEncryptedSaveFromARealVitaIsRefused() {
        pcSave()
        box.put(box.src, "$save/sce_pfs/files.db", ByteArray(100))
        assertNull(converter.detect(box.source(save)))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source(save), box.target(UnitKind.FOLDER, unitPath, exists = false, key = save))
        }
        assertTrue("encrypted save from a real PS Vita" in e.message!! && "Import from PS Vita" in e.message!!, e.message)

        box.put(box.src, "PCSB00245/slot0/sce_pfs/files.db", ByteArray(100)) // deeper down counts too
        assertNull(converter.detect(box.source("PCSB00245")))
        val nested = assertFailsWith<ConvertException> {
            converter.plan(box.source("PCSB00245"), box.target(UnitKind.FOLDER, unitPath, exists = false, key = save))
        }
        assertTrue("encrypted save from a real PS Vita" in nested.message!!, nested.message)
    }

    @Test
    fun anEmptyTitleIdFolderIsNoSave() {
        box.src.mkdirs(RelPath.of("$save/sce_sys"))
        assertNull(converter.detect(box.source(save)))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source(save), box.target(UnitKind.FOLDER, unitPath, exists = false, key = save))
        }
        assertEquals("\"$save\" is an empty folder, not a Vita save", e.message)
    }

    @Test
    fun foldersNotNamedLikeATitleIdAndFileTargetsAreRefused() {
        val target = box.target(UnitKind.FOLDER, unitPath, exists = false, key = save)
        for (name in listOf("pcse00082", "PCSE0008", "My Save")) {
            pcSave(name)
            assertNull(converter.detect(box.source(name)), name)
            assertFailsWith<ConvertException>(name) { converter.plan(box.source(name), target) }
        }
        pcSave()
        assertFailsWith<ConvertException> {
            converter.plan(box.source(save), box.target(UnitKind.FILE, "ux0/save.bin", exists = false, key = null))
        }
    }
}
