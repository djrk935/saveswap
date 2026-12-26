package dev.saveswap.app.feature.pc

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.components.SourcePicker
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.core.catalog.Catalog
import org.junit.Test
import org.robolectric.annotation.Config

private const val GAMEHUB = "GameHub Lite / BannerHub"
private const val UNCHECKED =
    "SaveSwap hasn't been checked with GameHub Lite / BannerHub on a Thor yet, so here it only reads and exports. " +
        "To test it, turn on \"Write through unchecked routes\" in Settings. Every write is still backed up first."
private const val VC = "files/usr/home/virtual_containers"

private val bottles = listOf(
    BottleRow("0/$VC/3939/drive_c", "ELDEN RING", "$VC/3939", "2 saves", "Dec 20"),
    BottleRow("0/$VC/4127/drive_c", "Dark Souls II: Scholar of the First Sin", "$VC/4127", "1 save", "Dec 24, 2025"),
    BottleRow("0/$VC/5530/drive_c", "Hades", "$VC/5530", "1 save", "Nov 2"),
    BottleRow("0/$VC/6012/drive_c", "Cyberpunk 2077", "$VC/6012", "0 saves", "–"),
    BottleRow("0/files/usr/home/containers/1/drive_c", "1", "files/usr/home/containers/1", "…", "…"),
)

private const val DRIVE_C = "files/usr/home/virtual_containers/3939/drive_c"
private const val CODEX = "$DRIVE_C/users/Public/Documents/Steam/CODEX"
// In saveRows' order: named games A to Z, then the games no folder names.
private val saves = listOf(
    SaveRow("$CODEX/1245620", "1245620", "ELDEN RING", "CODEX", false, "Dec 20", "48 KB"),
    SaveRow("$DRIVE_C/users/steamuser/AppData/Roaming/GSE Saves/1245620", "1245620", "ELDEN RING", "GSE (gbe_fork)", false, "Dec 24, 2025", "12.6 MB"),
    SaveRow("$DRIVE_C/users/steamuser/AppData/Roaming/OnlineFix/739630", "739630", "Phasmophobia", null, true, "Dec 2", "1.4 MB"),
    SaveRow("$DRIVE_C/users/steamuser/Saved Games/1145360", "1145360", "Unknown game", null, true, "Nov 2", "312 KB"),
)
private val skipped = "SaveSwap skipped some folders" to "drive_c/users/steamuser/Documents is a link to an Android folder; SaveSwap didn't follow it."

private val saveFacts = listOf(
    "App ID" to "1245620",
    "Emulator" to "CODEX",
    "On this Thor" to "3 files · 48 KB · changed Dec 20",
    "Folder" to "drive_c/users/Public/Documents/Steam/CODEX/1245620",
)
private val undoStub = StubInfo("Kept in SaveSwap/Backups", serial = "21:14", date = "Dec 25, 2026")
private val goneSave = SaveUi(saveFacts.map { if (it.first == "On this Thor") it.first to "Gone" else it }, null, null, gone = true, exporting = false, undo = null)

private val noPicker = SourcePicker({}, {})

/** The PC-game screens at both Thor sizes: a PC app's bottles, a bottle, one save, and the two pick flows. */
class PcShots : ShotTest() {
    // ---- A PC app's bottles ----------------------------------------------------------------------------------

    @Test
    fun pcApp() = shoot("pc-app") { PcAppShot(PcAppUi.Loaded(bottles, emptyList(), "")) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun pcAppLargestText() = shoot("pc-app-largest-text") { PcAppShot(PcAppUi.Loaded(bottles, emptyList(), "")) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun pcAppLarge() = shoot("pc-app") { PcAppShot(PcAppUi.Loaded(bottles, emptyList(), "")) }

    @Test
    fun pcAppFocus() = shoot("pc-app-focus", keyboard = true, act = {
        compose.onNodeWithText("ELDEN RING").requestFocus()
        compose.onNodeWithText("ELDEN RING").assertIsFocused()
    }) { PcAppShot(PcAppUi.Loaded(bottles, emptyList(), "")) }

    @Test
    fun pcAppLoading() = shoot("pc-app-loading") { PcAppShot(PcAppUi.Loading("Looking for bottles in $GAMEHUB…")) }

    @Test
    fun pcAppEmpty() = shoot("pc-app-empty") { PcAppShot(emptyApp()) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun pcAppEmptyLarge() = shoot("pc-app-empty") { PcAppShot(emptyApp()) }

    @Test
    fun pcAppError() = shoot("pc-app-error") {
        PcAppShot(PcAppUi.Failed("SaveSwap can't open $GAMEHUB", "Allow SaveSwap into $GAMEHUB first."))
    }

    @Test
    fun pcAppReadOnly() = shoot("pc-app-readonly") {
        val notes = listOf("SaveSwap needs Winlator's file provider. If you turned it off in Winlator's settings, turn it back on and restart Winlator.")
        // Containers keep their own names; the games found in each go under it.
        val rows = listOf(
            BottleRow("0/files/imagefs/home/xuser-1/.wine/drive_c", "Main", "files/imagefs/home/xuser-1", "2 saves", "Dec 21", games = "DARK SOULS II, ELDEN RING"),
            BottleRow("0/files/imagefs/home/xuser-2/.wine/drive_c", "Old DX9", "files/imagefs/home/xuser-2", "1 save", "Nov 30", games = "DARK SOULS II"),
            BottleRow("0/files/imagefs/home/xuser-3/.wine/drive_c", "Container 3", "files/imagefs/home/xuser-3", "0 saves", "–"),
        )
        PcAppShot(PcAppUi.Loaded(rows, notes, ""), app = "Winlator Cmod / Ludashi", readOnly = true)
    }

    // ---- One bottle ------------------------------------------------------------------------------------------

    @Test
    fun bottle() = shoot("bottle") { BottleShot(BottleUi(null, SavesUi.Loaded(saves, skipped))) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun bottleLargestText() = shoot("bottle-largest-text") { BottleShot(BottleUi(null, SavesUi.Loaded(saves, skipped))) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun bottleLarge() = shoot("bottle") { BottleShot(BottleUi(null, SavesUi.Loaded(saves, skipped))) }

    @Test
    fun bottleFocus() = shoot("bottle-focus", keyboard = true, act = {
        compose.onNodeWithText("Restore a Ludusavi backup…").requestFocus()
        compose.onNodeWithText("Restore a Ludusavi backup…").assertIsFocused()
    }) { BottleShot(BottleUi(null, SavesUi.Loaded(saves, skipped))) }

    @Test
    fun bottleLoading() = shoot("bottle-loading") { BottleShot(BottleUi(null, SavesUi.Loading), title = "3939") }

    @Test
    fun bottleEmpty() = shoot("bottle-empty") { BottleShot(BottleUi(null, SavesUi.Loaded(emptyList(), null)), title = "3939") }

    @Test
    fun bottleError() = shoot("bottle-error") {
        BottleShot(BottleUi(null, SavesUi.Failed("Can't list drive_c/users: GameHub Lite / BannerHub's file provider stopped answering.")), title = "3939")
    }

    @Test
    fun bottleReadOnly() = shoot("bottle-readonly") { BottleShot(BottleUi(UNCHECKED, SavesUi.Loaded(saves, null))) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun bottleReadOnlyLarge() = shoot("bottle-readonly") { BottleShot(BottleUi(UNCHECKED, SavesUi.Loaded(saves, null))) }

    // ---- One Steam-emulator save -----------------------------------------------------------------------------

    @Test
    fun save() = shoot("steam-save") { SaveShot(SaveUi(saveFacts, null, null, gone = false, exporting = false, undo = undoStub)) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun saveLargestText() = shoot("steam-save-largest-text") { SaveShot(SaveUi(saveFacts, null, null, gone = false, exporting = false, undo = undoStub)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun saveLarge() = shoot("steam-save") { SaveShot(SaveUi(saveFacts, null, null, gone = false, exporting = false, undo = undoStub)) }

    @Test
    fun saveFocus() = shoot("steam-save-focus", keyboard = true, act = {
        compose.onNodeWithText("Replace with a newer save…").requestFocus()
        compose.onNodeWithText("Replace with a newer save…").assertIsFocused()
    }) { SaveShot(SaveUi(saveFacts, null, null, gone = false, exporting = false, undo = null)) }

    @Test
    fun saveReadOnly() = shoot("steam-save-readonly") { SaveShot(SaveUi(saveFacts, UNCHECKED, null, gone = false, exporting = false, undo = undoStub)) }

    @Test
    fun saveGone() = shoot("steam-save-gone") { SaveShot(goneSave) }

    /** While another change is written Replace, Export and Undo wait; the notice holds the D-pad until Replace takes it back. */
    @Test
    fun saveWriting() {
        var writing by mutableStateOf(false)
        shoot("steam-save-writing", keyboard = true, act = {
            val replace = compose.onNodeWithText("Replace with a newer save…")
            replace.assertIsFocused()
            writing = true
            compose.waitForIdle()
            listOf("Replace with a newer save…", "Export", "Undo last replace").forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
            compose.onNode(isFocused(), useUnmergedTree = true).assert(hasAnyDescendant(hasText("Another change is still being written")))
            writing = false
            compose.waitForIdle()
            replace.assertIsFocused()
            writing = true
        }) { SaveShot(SaveUi(saveFacts, null, null, gone = false, exporting = false, undo = undoStub, writing = writing)) }
    }

    @Test
    fun saveGoneFocus() = shoot("steam-save-gone-focus", keyboard = true, act = {
        // No action is on: the notice that says why takes the D-pad's focus by itself.
        compose.onNode(isFocused(), useUnmergedTree = true).assert(hasAnyDescendant(hasText("This save folder is gone")))
    }) { SaveShot(goneSave) }

    // ---- Pick flows ------------------------------------------------------------------------------------------

    @Test
    fun ludusavi() = shoot("ludusavi-pick") { LudusaviShot(PickStep.Waiting) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun ludusaviLarge() = shoot("ludusavi-pick") { LudusaviShot(PickStep.Waiting) }

    @Test
    fun ludusaviFocus() = shoot("ludusavi-pick-focus", keyboard = true, act = {
        compose.onNodeWithText("Pick a file or zip").requestFocus()
        compose.onNodeWithText("Pick a file or zip").assertIsFocused()
    }) { LudusaviShot(PickStep.Waiting) }

    @Test
    fun ludusaviWorking() = shoot("ludusavi-pick-working") { LudusaviShot(PickStep.Working("Checking ELDEN RING's files…")) }

    @Test
    fun ludusaviRefused() = shoot("ludusavi-pick-refused") {
        LudusaviShot(
            PickStep.Refused(
                "No Ludusavi backup in Download",
                "A Ludusavi backup is a folder with a mapping.yaml file. Pick the game's folder from the backup folder, or a zip of it.",
            ),
        )
    }

    @Test
    fun ludusaviChoose() = shoot("ludusavi-pick-choose") { LudusaviShot(ludusaviGames()) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun ludusaviChooseLargestText() = shoot("ludusavi-pick-choose-largest-text") { LudusaviShot(ludusaviGames()) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun ludusaviChooseLarge() = shoot("ludusavi-pick-choose") { LudusaviShot(ludusaviGames()) }

    @Test
    fun steamChoose() = shoot("steam-pick-choose") { SteamShot(steamRoots()) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun steamChooseLarge() = shoot("steam-pick-choose") { SteamShot(steamRoots()) }

    @Test
    fun steamRefused() = shoot("steam-pick-refused") {
        SteamShot(
            PickStep.Refused(
                "This bottle has no save folder for app 1245620 yet",
                "Start the game once in this bottle and let it save, then replace that save instead.",
            ),
        )
    }

    @Test
    fun steamReadOnly() = shoot("steam-pick-readonly") { SteamShot(PickStep.Waiting, block = UNCHECKED) }

    @Test
    fun steamReadOnlyFocus() = shoot("steam-pick-readonly-focus", keyboard = true, act = {
        // The pickers are off: the notice that says why leads.
        compose.onNode(isFocused(), useUnmergedTree = true).assert(hasAnyDescendant(hasText("Writes are off for now")))
    }) { SteamShot(PickStep.Waiting, block = UNCHECKED) }

    /** While another change is written the pickers wait, and the D-pad moves from them to the notice and back. */
    @Test
    fun steamWriting() {
        var writing by mutableStateOf(false)
        shoot("steam-pick-writing", keyboard = true, act = {
            val pick = compose.onNodeWithText("Pick a file or zip")
            pick.assertIsFocused()
            writing = true
            compose.waitForIdle()
            pick.assertIsNotEnabled()
            compose.onNodeWithText("Pick a folder").assertIsNotEnabled()
            compose.onNode(isFocused(), useUnmergedTree = true).assert(hasAnyDescendant(hasText("Another change is still being written")))
            writing = false
            compose.waitForIdle()
            pick.assertIsFocused()
            writing = true
        }) { SteamShot(PickStep.Waiting, writing = writing) }
    }
}

private fun emptyApp() = PcAppUi.Loaded(
    emptyList(),
    emptyList(),
    "SaveSwap looked in /data/data/gamehub.lite/$VC and /data/data/gamehub.lite/files/usr/home/containers. " +
        "Start a game in $GAMEHUB once so it sets up its bottle, then come back.",
)

private fun ludusaviGames() = PickStep.Choose(
    "Games in ludusavi-backup",
    listOf(
        ChoiceRow("ELDEN RING", "ELDEN RING", null, meta = listOf("Dec 24", "3 files")),
        ChoiceRow("Hades", "Hades", null, meta = listOf("Dec 22, 2025", "12 files")),
        ChoiceRow("Hollow Knight", "Hollow Knight", null, problem = "mapping.yaml isn't valid YAML: line 4"),
    ),
)

private fun steamRoots() = PickStep.Choose(
    "Where the save for app 1245620 goes",
    listOf(
        ChoiceRow("add:a", "CODEX", "drive_c/users/Public/Documents/Steam/CODEX/1245620 (new folder)", chip = "Same as on the PC"),
        ChoiceRow("add:b", "GSE (gbe_fork)", "drive_c/users/steamuser/AppData/Roaming/GSE Saves/1245620"),
    ),
)

@Composable
private fun PcAppShot(ui: PcAppUi, app: String = GAMEHUB, readOnly: Boolean = false) {
    ShellFrame(title = app, subtitle = null, selected = Section.EMULATORS, onSelect = {}, onBack = {}, actions = { PcAppActions(readOnly) }) {
        PcAppScreen(app, ui, rememberLazyListState(), remember { FocusMemory() }, onOpen = {}, onRetry = {})
    }
}

@Composable
private fun BottleShot(ui: BottleUi, title: String = "ELDEN RING") {
    ShellFrame(
        title = title,
        subtitle = "$GAMEHUB › bottle 3939",
        selected = Section.EMULATORS,
        onSelect = {},
        onBack = {},
        actions = { BottleActions(readOnly = ui.block != null, onNickname = {}) },
    ) {
        BottleScreen(ui, rememberLazyListState(), remember { FocusMemory() }, onRestore = {}, onImport = {}, onOpen = {}, onRetry = {})
    }
}

@Composable
private fun SaveShot(ui: SaveUi) {
    ShellFrame(title = "ELDEN RING", subtitle = "$GAMEHUB › ELDEN RING", selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        SteamSaveScreen(ui, onReplace = {}, onExport = {}, onUndo = {})
    }
}

@Composable
private fun LudusaviShot(step: PickStep) {
    ShellFrame(title = "Restore a Ludusavi backup", subtitle = "$GAMEHUB › ELDEN RING", selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        PickScreen(step, null, LUDUSAVI_INTRO, LudusaviHints, noPicker, rememberLazyListState(), remember { FocusMemory() }, onChoose = {})
    }
}

@Composable
private fun SteamShot(step: PickStep, block: String? = null, writing: Boolean = false) {
    ShellFrame(title = "Replace a Steam-emulator save", subtitle = "$GAMEHUB › ELDEN RING", selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        PickScreen(
            step, block, STEAM_INTRO, steamPcHints(Catalog.bundled().steamEmulatorRoots), noPicker, rememberLazyListState(), remember { FocusMemory() },
            onChoose = {}, writing = writing,
        )
    }
}
