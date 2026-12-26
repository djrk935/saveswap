package dev.saveswap.app.engine

import dev.saveswap.core.fs.LocalVfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/** The data root a backup goes back into ([chooseRoot]): the one it names, else the one that can be told, else none. */
class RootChoiceTest {
    private fun root(label: String) = DataRootView(LocalVfs(File(".")), label, null, emptyList())

    private val internal = root("/storage/emulated/0/Android/data/org.dolphinemu.dolphinemu/files")
    private val card = root("/storage/1234-ABCD/dolphin-emu")
    private val zip = "SaveSwap/Backups/dolphin/GALE01-1a2b3c4d/2026-12-24_210307.zip"

    private fun choose(named: String?, vararg holding: DataRootView, roots: List<DataRootView> = listOf(internal, card)) =
        chooseRoot("Dolphin", roots, named, zip) { it in holding }

    private fun refusal(named: String?, vararg holding: DataRootView, roots: List<DataRootView> = listOf(internal, card)): String? =
        assertThrows(UserException::class.java) { choose(named, *holding, roots = roots) }.message

    @Test
    fun takesTheRootTheBackupNames() {
        // Even when the save is in the other one now.
        assertSame(card, choose(card.id, internal))
    }

    @Test
    fun refusesANamedRootItCantReach() {
        assertEquals(
            "This backup is from /storage/9C33-6BBD/dolphin-emu, which SaveSwap can't reach now. Check that the folder is still there, then try again.",
            refusal("/storage/9C33-6BBD/dolphin-emu", internal, card),
        )
    }

    @Test
    fun aNamedRootLeftOutAsUnusedSaysWhy() {
        val note = "RetroArch is set to keep saves next to your games, so it doesn't use its saves folder. Add your ROM folders."
        val why = assertThrows(UserException::class.java) {
            chooseRoot("RetroArch", listOf(card), "/storage/emulated/0/RetroArch/saves", zip, listOf(note)) { false }
        }.message
        assertEquals("This backup is from /storage/emulated/0/RetroArch/saves. $note", why)
    }

    @Test
    fun anOlderBackupGoesToTheOnlyRootHoldingItsSave() {
        assertSame(card, choose(null, card))
    }

    @Test
    fun anOlderBackupOfAGoneSaveGoesToTheOnlyRoot() {
        assertSame(card, choose(null, roots = listOf(card)))
    }

    @Test
    fun anOlderBackupIsRefusedWhenTheRootCantBeTold() {
        val why = "Dolphin has more than one save folder, and this older backup doesn't say which one it came from, so SaveSwap won't guess. " +
            "To put it back by hand, unzip $zip into the right one."
        assertEquals(why, refusal(null))
        assertEquals(why, refusal(null, internal, card))
    }
}
