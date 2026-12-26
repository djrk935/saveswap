package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.PsfEntry
import dev.saveswap.core.parse.ParseFixtures.le32
import dev.saveswap.core.parse.ParseFixtures.patch
import dev.saveswap.core.parse.ParseFixtures.psf
import dev.saveswap.core.parse.ParseFixtures.psfArray
import dev.saveswap.core.parse.ParseFixtures.psfInt
import dev.saveswap.core.parse.ParseFixtures.psfString
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ParamSfoTest {
    private val ps3 = psf(
        psfArray("ACCOUNT_ID", "0000000000000000".toByteArray()),
        psfString("CATEGORY", "SD", 4),
        psfInt("PARENTAL_LEVEL", 1),
        psfString("SAVEDATA_DIRECTORY", "BLUS30443-SAVE00", 64),
        psfString("SUB_TITLE", "Chapter 3", 128),
        psfString("TITLE", "Demon's Souls™", 128),
    )

    @Test
    fun readsPs3SaveKeys() {
        val sfo = assertNotNull(ParamSfo.parse(ps3))
        assertEquals("BLUS30443-SAVE00", sfo.string("SAVEDATA_DIRECTORY"))
        assertEquals("Demon's Souls™", sfo.string("TITLE"))
        assertEquals("Chapter 3", sfo.string("SUB_TITLE"))
        assertEquals("0000000000000000", sfo.string("ACCOUNT_ID"))
        assertEquals(1, sfo.int("PARENTAL_LEVEL"))
        assertNull(sfo.int("TITLE"))
        assertNull(sfo.string("PARENTAL_LEVEL"))
        assertNull(sfo.string("MISSING"))
        assertEquals(
            listOf("ACCOUNT_ID", "CATEGORY", "PARENTAL_LEVEL", "SAVEDATA_DIRECTORY", "SUB_TITLE", "TITLE"),
            sfo.keys.toList(),
        )
    }

    @Test
    fun readsPspAndVitaKeys() {
        val psp = assertNotNull(
            ParamSfo.parse(
                psf(
                    psfString("CATEGORY", "MS", 4),
                    psfArray("SAVEDATA_PARAMS", ByteArray(128) { it.toByte() }),
                    psfString("SAVEDATA_DIRECTORY", "ULUS10041DATA00", 64),
                    psfString("SAVEDATA_TITLE", "Slot 1", 128),
                    psfString("TITLE", "Lumines", 128),
                ),
            ),
        )
        assertEquals("ULUS10041DATA00", psp.string("SAVEDATA_DIRECTORY"))
        assertEquals("Lumines", psp.string("TITLE"))
        assertEquals("Slot 1", psp.string("SAVEDATA_TITLE"))

        val vita = assertNotNull(
            ParamSfo.parse(
                psf(
                    psfString("INSTALL_DIR_SAVEDATA", "PCSE00082", 16),
                    psfString("TITLE", "Persona 4 Golden", 128),
                    psfString("TITLE_ID", "PCSE00120", 12),
                ),
            ),
        )
        assertEquals("PCSE00082", vita.string("INSTALL_DIR_SAVEDATA"))
        assertEquals("PCSE00120", vita.string("TITLE_ID"))
        assertEquals("Persona 4 Golden", vita.string("TITLE"))
    }

    @Test
    fun stringsStopAtTheFirstNul() {
        val sfo = assertNotNull(ParamSfo.parse(psf(PsfEntry("TITLE", 0x0204, "ABC\u0000XYZ\u0000".toByteArray(), 8))))
        assertEquals("ABC", sfo.string("TITLE"))
        val noNul = assertNotNull(ParamSfo.parse(psf(PsfEntry("TITLE", 0x0204, "ABCD".toByteArray(), 4))))
        assertEquals("ABCD", noNul.string("TITLE"))
    }

    @Test
    fun keepsTheBitsOfLargeUnsignedIntegers() {
        val sfo = assertNotNull(ParamSfo.parse(psf(psfInt("ATTRIBUTE", -1))))
        assertEquals(-1, sfo.int("ATTRIBUTE"))
    }

    @Test
    fun skipsUnknownFormatsAndOddIntegers() {
        val sfo = assertNotNull(
            ParamSfo.parse(
                psf(
                    PsfEntry("ODD_FORMAT", 0x0999, byteArrayOf(1, 2, 3, 4), 4),
                    PsfEntry("SHORT_INT", 0x0404, byteArrayOf(1, 2), 4),
                    psfString("TITLE", "Kept"),
                ),
            ),
        )
        assertEquals(setOf("TITLE"), sfo.keys)
        assertNull(sfo.string("ODD_FORMAT"))
        assertNull(sfo.int("SHORT_INT"))
        assertEquals("Kept", sfo.string("TITLE"))
    }

    @Test
    fun anEmptyTableIsStillAPsf() {
        assertEquals(emptySet(), assertNotNull(ParamSfo.parse(psf())).keys)
    }

    @Test
    fun rejectsWrongMagicAndEveryTruncation() {
        assertNull(ParamSfo.parse(ps3.patch(1, "X".toByteArray())))
        assertNull(ParamSfo.parse(ByteArray(0)))
        assertNull(ParamSfo.parse("\u0000PSF".toByteArray()))
        // The last entry (TITLE) is padded to 128 bytes, so cuts inside that padding still hold every value.
        val lastValueEnd = ps3.size - 128 + "Demon's Souls™".toByteArray().size + 1
        for (n in 0 until lastValueEnd) assertNull(ParamSfo.parse(ps3.copyOf(n)), "cut at $n")
        assertEquals("Demon's Souls™", ParamSfo.parse(ps3.copyOf(lastValueEnd))?.string("TITLE"))
    }

    @Test
    fun rejectsBrokenTables() {
        val keyTable = 20 + 16 * 6
        // Key table overlapping the index.
        assertNull(ParamSfo.parse(ps3.patch(8, le32(keyTable - 1))))
        // Data table before the key table, or past the end.
        assertNull(ParamSfo.parse(ps3.patch(12, le32(keyTable - 4))))
        assertNull(ParamSfo.parse(ps3.patch(12, le32(ps3.size + 1))))
        // Entry count larger than the index can hold, and a huge one.
        assertNull(ParamSfo.parse(ps3.patch(16, le32(7))))
        assertNull(ParamSfo.parse(ps3.patch(16, le32(-1))))
        // A key offset outside the key table.
        assertNull(ParamSfo.parse(ps3.patch(20, byteArrayOf(0x00, 0x7F))))
        // A data offset past the end of the file.
        assertNull(ParamSfo.parse(ps3.patch(20 + 5 * 16 + 12, le32(ps3.size))))
        // A length that runs past the end of the file.
        assertNull(ParamSfo.parse(ps3.patch(20 + 5 * 16 + 4, le32(-2))))
        // A key with no NUL before the data table.
        val oneKey = psf(psfString("TITLE", "x"))
        val noNul = oneKey.copyOf().also { it.fill('A'.code.toByte(), 20 + 16, 20 + 16 + 8) }
        assertNull(ParamSfo.parse(noNul))
        // Two entries with the same key, and an empty key.
        assertNull(ParamSfo.parse(psf(psfString("TITLE", "a"), psfString("TITLE", "b"))))
        assertNull(ParamSfo.parse(psf(psfString("", "a"))))
    }

    @Test
    fun refusesOversizedInput() {
        val big = ps3.copyOf(ParamSfo.MAX_BYTES + 1)
        assertNull(ParamSfo.parse(big))
    }
}
