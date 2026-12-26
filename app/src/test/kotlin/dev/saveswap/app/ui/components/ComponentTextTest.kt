package dev.saveswap.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The components' own words: the stub's lines and the "looks stuck" note. */
class ComponentTextTest {
    @Test
    fun theStubKeepsShortFoldersWholeAndCutsALongOneInTheMiddle() {
        assertEquals(listOf("SaveSwap/", "Backups/", "eden/"), stubLines("SaveSwap/Backups/eden/"))
        assertEquals(listOf("0100F2C0115B6000\n2026-12-25_21-14-03.zip"), stubLines("0100F2C0115B6000\n2026-12-25_21-14-03.zip"))
        val long = "Pokemon Mystery Dungeon - Explorers of Sky (USA)"
        val lines = stubLines("SaveSwap/Backups/retroarch/$long-1a2b3c4d")
        val cut = lines.last()
        assertEquals(36, cut.length)
        assertTrue(cut, cut.startsWith("Pokemon Mystery D…") && cut.endsWith("(USA)-1a2b3c4d"))
    }

    @Test
    fun aChangeLooksStuckAfterTwoMinutesOnOneStage() {
        assertNull(stuckNote(null, 10 * 60_000L))
        assertNull(stuckNote(1_000L, 1_000L + STUCK_AFTER_MS - 1))
        assertEquals(
            "It looks stuck. If it stays like this, force-stop SaveSwap in Android's settings. That is safe: SaveSwap recorded " +
                "the change before it began, and shows it with its backup the next time it starts.",
            stuckNote(1_000L, 1_000L + STUCK_AFTER_MS),
        )
    }
}
