package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.ps1Card
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class DuckStationNamesTest {
    // DuckStation's SanitizeFileName as each OS applies it (src/common/file_system.cpp).
    private fun windows(title: String): String {
        val s = title.map { if (it.code <= 31 || it in "/\\<>:\"|?*") '_' else it }.joinToString("")
        return if (s.endsWith(".")) s.dropLast(1) + "_" else s
    }

    private fun android(title: String): String = title.map { if (it.code <= 31 || it in "/*") '_' else it }.joinToString("")

    @Test
    fun windowsAndAndroidNamesNormalizeToTheSameKey() {
        val titles = listOf(
            "Final Fantasy VII: Disc 1",
            "What? <Really> \"Yes\" | No",
            "Back\\Slash and Star*",
            "Tab\tName",
            "Mr. Driller G.",
            "Plain Title (USA)",
        )
        for (t in titles) {
            assertEquals(DuckStationNames.normalize(windows(t)), DuckStationNames.normalize(android(t)), t)
        }
        assertEquals("Final Fantasy VII_ Disc 1", DuckStationNames.normalize("Final Fantasy VII: Disc 1"))
        assertNotEquals(DuckStationNames.normalize("Crash Bandicoot"), DuckStationNames.normalize("Crash Bandicoot 2"))
    }

    @Test
    fun perGameCardNamesFromBothBuildsMatchThroughCardKeyThenNormalize() {
        // The real flow: Windows "<sanitized title>_1.mcd" on the PC against the Android name on the Thor.
        for (t in listOf("Final Fantasy VII: Disc 1", "Mr. Driller G.", "What? <Really> \"Yes\" | No", "Plain (USA)")) {
            val pc = assertNotNull(DuckStationNames.cardKey(windows(t) + "_1.mcd"), t)
            val thor = assertNotNull(DuckStationNames.cardKey(android(t) + "_1.mcd"), t)
            assertEquals(DuckStationNames.normalize(pc), DuckStationNames.normalize(thor), t)
        }
    }

    @Test
    fun cardKeyDropsThePerGameSuffixOrTheExtension() {
        assertEquals("Final Fantasy VII_ Disc 1", DuckStationNames.cardKey("Final Fantasy VII_ Disc 1_1.mcd"))
        assertEquals("Final Fantasy VII: Disc 1", DuckStationNames.cardKey("Final Fantasy VII: Disc 1_1.mcd"))
        assertEquals("SLUS-00594", DuckStationNames.cardKey("SLUS-00594_1.MCD"))
        assertEquals("shared_card_2", DuckStationNames.cardKey("shared_card_2.mcd"))
        assertEquals("Crash Bandicoot (USA)", DuckStationNames.cardKey("Crash Bandicoot (USA).srm"))
        assertEquals("Spyro_1", DuckStationNames.cardKey("Spyro_1.gme"))
        assertEquals("epsxe000", DuckStationNames.cardKey("epsxe000.mcr"))
        assertNull(DuckStationNames.cardKey("notes.txt"))
        assertNull(DuckStationNames.cardKey("no extension"))
        assertNull(DuckStationNames.cardKey("_1.mcd"))
        assertNull(DuckStationNames.cardKey(".mcd"))
    }
}

class Ps1CardFormatTest {
    private val card = ps1Card()

    @Test
    fun rawCardsPassThroughUnderEveryRawExtension() {
        for (ext in listOf("mcd", "mcr", "mc", "srm", "psm", "ps", "ddf", "bin", "mci", "sav", "vm1", "vmc", "MCR")) {
            assertSame(card, Ps1CardFormat.toRaw("Game.$ext", card), ext)
        }
    }

    @Test
    fun headeredFormatsLoseTheirHeader() {
        val gme = ByteArray(3904).also { "123-456-STD".toByteArray().copyInto(it) } + card
        assertContentEquals(card, Ps1CardFormat.toRaw("Game.gme", gme))
        val vgs = ByteArray(64).also { "VgsM".toByteArray().copyInto(it) } + card
        assertContentEquals(card, Ps1CardFormat.toRaw("Game.mem", vgs))
        assertContentEquals(card, Ps1CardFormat.toRaw("Game.VGS", vgs))
        // DuckStation reads a 131,072-byte .gme as a raw card in disguise.
        assertSame(card, Ps1CardFormat.toRaw("Game.gme", card))
    }

    @Test
    fun refusesWrongSizesMagicOrExtensions() {
        assertNull(Ps1CardFormat.toRaw("Game.mcd", card.copyOf(131071)))
        assertNull(Ps1CardFormat.toRaw("Game.mcd", card + byteArrayOf(0)))
        // A GBA 1 Mbit .sav is also 131,072 bytes; without the "MC" header frame it is not a PS1 card.
        assertNull(Ps1CardFormat.toRaw("Pokemon.sav", ByteArray(131072) { 0xFF.toByte() }))
        assertNull(Ps1CardFormat.toRaw("Game.gme", ByteArray(3904) + card.copyOf(131000)))
        assertNull(Ps1CardFormat.toRaw("Game.gme", ByteArray(3904) + ByteArray(131072)))
        assertNull(Ps1CardFormat.toRaw("Game.mem", ByteArray(64) + card))
        assertNull(Ps1CardFormat.toRaw("Game.vgs", ByteArray(64).also { "VgsM".toByteArray().copyInto(it) } + card + byteArrayOf(0)))
        assertNull(Ps1CardFormat.toRaw("Game.psx", ByteArray(256) + card))
        assertNull(Ps1CardFormat.toRaw("Game.txt", card))
        assertNull(Ps1CardFormat.toRaw("Game", card))
        assertNull(Ps1CardFormat.toRaw("Game.mcd", ByteArray(0)))
    }
}

class Ps2CardSizeTest {
    @Test
    fun classifiesEveryCardSize() {
        for ((mb, factor) in listOf(8 to 1L, 16 to 2L, 32 to 4L, 64 to 8L)) {
            assertEquals(Ps2CardType(mb, hasEcc = true), Ps2CardSize.classify(8_650_752L * factor))
            assertEquals(Ps2CardType(mb, hasEcc = false), Ps2CardSize.classify(8_388_608L * factor))
            assertNull(Ps2CardSize.classify(8_650_752L * factor + 1))
            assertNull(Ps2CardSize.classify(8_388_608L * factor - 1))
        }
        for (other in listOf(0L, -1L, 131_072L, 1_081_344L, 4_325_376L, 138_412_032L, Long.MAX_VALUE)) {
            assertNull(Ps2CardSize.classify(other), "$other")
        }
    }
}
