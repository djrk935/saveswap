package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Source
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SonyRetroArchConvertersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }

    @Test
    fun theRegistryHoldsEachOfThisPartsConvertersOnce() {
        assertEquals(
            listOf(
                ConverterIds.PS1_CARD, ConverterIds.PS2_CARD, ConverterIds.PS2_FOLDER_CARD_SAVE, ConverterIds.PS3_SAVEDATA,
                ConverterIds.PSP_SAVEDATA, ConverterIds.VITA_SAVEDATA, ConverterIds.RETROARCH_SRM,
            ),
            SonyRetroArchConverters.all.map { it.id },
        )
    }

    @Test
    fun detectNeverThrowsAndPlanOnlyRefusesForOddPicks() {
        box.src.mkdirs(RelPath.of("empty"))
        box.put(box.src, "zero.bin", ByteArray(0))
        box.put(box.src, "PARAM.SFO", byteArrayOf(1, 2, 3))
        box.put(box.src, "outside/x", byteArrayOf(1))
        Files.createSymbolicLink(File(tmp.root, "src/link").toPath(), File(tmp.root, "src/outside").toPath())
        box.put(box.src, "holder/real.srm", byteArrayOf(1))
        Files.createSymbolicLink(File(tmp.root, "src/holder/PCSE00082").toPath(), File(tmp.root, "src/outside").toPath())
        val picks = listOf(
            Source(box.src, RelPath.of("missing"), "missing"),
            box.source("empty"),
            box.source("zero.bin"),
            box.source("PARAM.SFO"),
            box.source("link"),
            box.source("holder"),
            Source(box.src, RelPath.ROOT, "everything"),
        )
        for (converter in SonyRetroArchConverters.all) {
            for (pick in picks) {
                assertNull(converter.detect(pick), "${converter.id} on ${pick.displayName}")
                for (kind in UnitKind.values()) {
                    val target = box.target(kind, "unit/x.ps2", exists = false, key = null)
                    assertFailsWith<ConvertException>("${converter.id} on ${pick.displayName}") { converter.plan(pick, target) }
                }
            }
        }
    }

    @Test
    fun sharedTextHelpers() {
        assertEquals("512 bytes", sizeText(512))
        assertEquals("128 KB", sizeText(131_072))
        assertEquals("8.3 MB", sizeText(8_650_752))
        assertEquals("1.5 GB", sizeText(3L shl 29))
        assertEquals("8,650,752 bytes", exactBytes(8_650_752))
        assertEquals("1 file", count(1, "file"))
        assertEquals("a, b, c, d, e, …", nameList(listOf("f", "e", "d", "c", "b", "a")))
        assertEquals("Chapter 3 Boletaria", oneLine(" Chapter 3\n\u0001 Boletaria\t"))
        assertNull(mismatchWarning("SLUS-21274", "slus-21274"))
        assertNull(mismatchWarning(null, "SLUS-21274"))
        assertEquals("This save is for A, but you picked B.", mismatchWarning("A", "B"))
    }
}
