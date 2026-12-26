package dev.saveswap.app.feature.emulator

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.model.GameSystem
import org.junit.Test
import org.robolectric.annotation.Config

/** One game's save at both Thor sizes: ready to replace, blocked by access or a read-only route, refused, picking, busy, waiting. */
class GameShots : ShotTest() {
    @Test
    fun main() = shoot("game-main") { Zelda(zelda) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun mainLargestText() = shoot("game-main-largest-text") { Zelda(zelda) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun mainLarge() = shoot("game-main") { Zelda(zelda) }

    /** The D-pad starts on Replace. */
    @Test
    fun focus() = shoot("game-focus", keyboard = true, act = {
        compose.onNodeWithText(REPLACE).requestFocus()
        compose.onNodeWithText(REPLACE).assertIsFocused()
    }) { Zelda(zelda) }

    @Test
    fun access() = shoot("game-access") { Zelda(zelda.copy(block = Block(ACCESS, access = true), exportBlock = EXPORT_BLOCK, undo = UndoState.LOADING)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun accessLarge() = shoot("game-access") { Zelda(zelda.copy(block = Block(ACCESS, access = true), exportBlock = EXPORT_BLOCK, undo = UndoState.LOADING)) }

    @Test
    fun readOnly() = shoot("game-readonly") { Game("Mcd001.ps2", "NetherSX2", "NetherSX2", card) }

    /** On a read-only route the D-pad starts on Export, and the reason above it stays in view. */
    @Test
    fun readOnlyFocus() = shoot("game-readonly-focus", keyboard = true, act = {
        compose.onNodeWithText("Export").assertIsFocused()
    }) { Game("Mcd001.ps2", "NetherSX2", "NetherSX2", card) }

    @Test
    fun noBackup() = shoot("game-nobackup") { Zelda(zelda.copy(undo = UndoState.NONE)) }

    @Test
    fun refusal() = shoot("game-refusal") { Zelda(zelda.copy(refusal = REFUSAL)) }

    /** A refused pick leads the D-pad, so its reason is read before Replace scrolls it away. */
    @Test
    fun refusalFocus() = shoot("game-refusal-focus", keyboard = true, act = {
        compose.onNode(isFocused()).assert(hasAnyDescendant(hasText(REFUSAL.title)))
    }) { Zelda(zelda.copy(refusal = REFUSAL)) }

    @Test
    fun choosing() = shoot("game-choosing") { Zelda(zelda.copy(choosing = true)) }

    @Test
    fun busy() = shoot("game-busy") { Zelda(zelda.copy(busy = "Checking 0100F2C0115B6000.zip…")) }

    /** While another change is written Replace, Export and Undo wait, and the D-pad moves from Replace to the notice and back. */
    @Test
    fun writing() {
        var writing by mutableStateOf(false)
        shoot("game-writing", keyboard = true, act = {
            val replace = compose.onNodeWithText(REPLACE)
            replace.assertIsFocused()
            writing = true
            compose.waitForIdle()
            listOf(REPLACE, "Export", "Undo last replace").forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
            compose.onNode(isFocused(), useUnmergedTree = true).assert(hasAnyDescendant(hasText("Another change is still being written")))
            writing = false
            compose.waitForIdle()
            replace.assertIsFocused()
            writing = true
        }) { Zelda(zelda.copy(writing = writing)) }
    }
}

private const val REPLACE = "Replace with newer save…"

private val REFUSAL = Refusal(
    "Can't use Screenshots.zip",
    "This doesn't look like a Switch save. Expected a Ryujinx save folder (the one named by 16 digits, or the 0 folder " +
        "inside it) or an Eden/yuzu title ID folder; found a folder with no save files in it.",
)

private const val ACCESS =
    "SaveSwap backs up every save before it changes it, in SaveSwap/Backups on this Thor. Turn on All files access in Settings first."

private const val EXPORT_BLOCK = "Exports go to SaveSwap/Exports on this Thor. Turn on All files access in Settings first."

private fun hints(system: GameSystem) = Catalog.bundled().pcHints.filter { system in it.systems }.map(::hintUi)

private val zelda = GameUi(
    facts = listOf(
        "Size" to "12.4 MB",
        "Changed" to "Dec 20, 21:14",
        "Where" to "/storage/emulated/0/Android/data/dev.eden.eden_emulator/files/nand/user/save/0000000000000000/" +
            "7A8E3C2B1D0F9E8A6A8F1C2E5B9D4F7A/0100F2C0115B6000",
        "Kind" to "Folder",
    ),
    block = null,
    exportBlock = null,
    undo = UndoState.READY,
    exporting = false,
    choosing = false,
    busy = null,
    refusal = null,
    hints = hints(GameSystem.SWITCH),
)

private val card = GameUi(
    facts = listOf(
        "Size" to "8.0 MB",
        "Changed" to "Dec 22, 19:02",
        "Where" to "/storage/emulated/0/Android/data/xyz.aethersx2.android/files/memcards/Mcd001.ps2",
        "Kind" to "Memory card, shared by every game on it",
    ),
    block = Block(
        "SaveSwap hasn't been checked with NetherSX2 on a Thor yet, so here it only reads and exports. To test it, turn on " +
            "\"Write through unchecked routes\" in Settings. Every write is still backed up first.",
        access = false,
    ),
    exportBlock = null,
    undo = UndoState.NONE,
    exporting = false,
    choosing = false,
    busy = null,
    refusal = null,
    hints = hints(GameSystem.PS2),
)

@Composable
private fun Zelda(ui: GameUi) = Game("The Legend of Zelda: Tears of the Kingdom", "0100F2C0115B6000", "Eden", ui)

@Composable
private fun Game(title: String, subtitle: String, emulator: String, ui: GameUi) {
    ShellFrame(
        title = title,
        subtitle = subtitle,
        selected = Section.EMULATORS,
        onSelect = {},
        onBack = {},
        actions = {
            IconButton(onClick = {}, modifier = Modifier.focusRing(CircleShape, gap = 0.dp)) {
                Icon(painterResource(Ic.edit), contentDescription = "Rename this game")
            }
        },
    ) {
        GameScreen(emulator, ui, onReplace = {}, onPickFile = {}, onPickFolder = {}, onCancel = {}, onExport = {}, onUndo = {}, onTurnOn = {})
    }
}
