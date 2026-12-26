package dev.saveswap.core.convert.retroarch

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.convert.sony.Sandbox
import dev.saveswap.core.model.UnitKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RetroArchSrmConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = RetroArchSrmConverter()
    private val srm = ByteArray(32768) { (it * 13).toByte() }

    @Test
    fun anSrmLandsUnderTheThorsRomNameInItsCoreFolder() {
        box.put(box.src, "pokemon red (usa).srm", srm)
        box.put(box.thor, "mGBA/Pokemon Red (USA).srm", ByteArray(32768))
        val source = box.source("pokemon red (usa).srm")
        val found = assertNotNull(converter.detect(source))
        assertEquals(ConverterIds.RETROARCH_SRM, found.converterId)
        assertEquals("RetroArch save, 32 KB", found.summary)
        assertEquals("pokemon red (usa)", found.gameKey)
        assertEquals(1, found.fileCount)
        assertEquals(32768L, found.totalBytes)

        val target = box.target(UnitKind.FILE, "mGBA/Pokemon Red (USA).srm", exists = true, key = "Pokemon Red (USA)")
        val plan = converter.plan(source, target)
        assertEquals(emptyList(), plan.warnings)
        assertFalse(plan.needsSecondConfirm)
        assertEquals(-1L, (plan.writes.single().content as Content.FromSource).length)
        plan.applyForTest()
        assertContentEquals(srm, box.read("mGBA/Pokemon Red (USA).srm"))
    }

    @Test
    fun aSavFromAnotherEmulatorIsAcceptedWithAWarning() {
        box.put(box.src, "pick/Metroid Fusion.SAV", srm)
        val found = assertNotNull(converter.detect(box.source("pick")))
        assertEquals("Save file from outside RetroArch (.sav), 32 KB", found.summary)
        assertEquals("Metroid Fusion", found.gameKey)
        val plan = converter.plan(box.source("pick"), box.target(UnitKind.FILE, "saves/Metroid Fusion.srm", exists = false, key = "Metroid Fusion"))
        assertEquals(listOf("Made outside RetroArch: most cores read it as is, but check in game."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        assertEquals(listOf("saves"), plan.mkdirs.map { it.value })
        plan.applyForTest()
        assertContentEquals(srm, box.read("saves/Metroid Fusion.srm"))
    }

    @Test
    fun anotherGameOrAnotherSizeNeedsASecondConfirm() {
        box.put(box.src, "Chrono Trigger (USA).srm", srm)
        box.put(box.thor, "Snes9x/Secret of Mana (USA).srm", ByteArray(8192))
        val target = box.target(UnitKind.FILE, "Snes9x/Secret of Mana (USA).srm", exists = true, key = "Secret of Mana (USA)")
        val plan = converter.plan(box.source("Chrono Trigger (USA).srm"), target)
        assertEquals(
            listOf(
                "This save is for Chrono Trigger (USA), but you picked Secret of Mana (USA).",
                "The new file is 32,768 bytes, but the current one is 8,192 bytes.",
            ),
            plan.warnings,
        )
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun refusesOtherFilesEmptyFilesSeveralFilesAndNonFileTargets() {
        val target = box.target(UnitKind.FILE, "saves/Game.srm", exists = false, key = "Game")
        box.put(box.src, "Game.dsv", srm)
        box.put(box.src, "Empty.srm", ByteArray(0))
        box.put(box.src, "two/a.srm", srm)
        box.put(box.src, "two/b.srm", srm)
        RandomAccessFile(File(tmp.root, "src/Huge.srm"), "rw").use { it.setLength((64L shl 20) + 1) } // sparse, so cheap
        for (pick in listOf("Game.dsv", "Empty.srm", "two", "Huge.srm")) {
            assertNull(converter.detect(box.source(pick)), pick)
            assertFailsWith<ConvertException>(pick) { converter.plan(box.source(pick), target) }
        }
        box.put(box.src, "Game.srm", srm)
        for (kind in listOf(UnitKind.CARD, UnitKind.FOLDER)) {
            assertFailsWith<ConvertException>(kind.name) {
                converter.plan(box.source("Game.srm"), box.target(kind, "saves/Game.srm", exists = false, key = "Game"))
            }
        }
    }
}
