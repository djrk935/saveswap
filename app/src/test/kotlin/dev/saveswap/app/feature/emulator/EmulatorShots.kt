package dev.saveswap.app.feature.emulator

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.components.ReadOnlyChip
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.theme.FocusMemory
import org.junit.Test
import org.robolectric.annotation.Config

/** One emulator's saves at both Thor sizes: Eden with profiles, two data roots, read-only, loading, error and empty. */
class EmulatorShots : ShotTest() {
    @Test
    fun list() = shoot("emulator-list") { Emulator("Eden", eden) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun listLargestText() = shoot("emulator-list-largest-text") { Emulator("Eden", eden) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun listLarge() = shoot("emulator-list") { Emulator("Eden", eden) }

    /** The D-pad starts on the first save. */
    @Test
    fun listFocus() = shoot("emulator-list-focus", keyboard = true, act = {
        compose.onNodeWithText(ZELDA).requestFocus()
        compose.onNodeWithText(ZELDA).assertIsFocused()
    }) { Emulator("Eden", eden) }

    @Test
    fun roots() = shoot("emulator-roots") { Emulator("melonDS", melon) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun rootsLarge() = shoot("emulator-roots") { Emulator("melonDS", melon) }

    @Test
    fun readOnly() = shoot("emulator-readonly") { Emulator("DuckStation", duck) }

    @Test
    fun loading() = shoot("emulator-loading") { Emulator("Azahar", EmulatorUi()) }

    @Test
    fun error() = shoot("emulator-error") {
        Emulator("Azahar", EmulatorUi(Phase.ERROR, error = "None of Azahar's folders exist yet. Start Azahar once, then come back."))
    }

    @Test
    fun empty() = shoot("emulator-empty") { Emulator("PPSSPP", ppsspp) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun emptyLarge() = shoot("emulator-empty") { Emulator("PPSSPP", ppsspp) }
}

private const val ZELDA = "The Legend of Zelda: Tears of the Kingdom"

private val eden = EmulatorUi(
    Phase.READY,
    subtitle = "Profile: Player",
    notes = listOf("1 save belongs to another Eden profile"),
    groups = listOf(
        RootGroup(
            "/storage/emulated/0/Android/data/dev.eden.eden_emulator/files",
            heading = false,
            profiles = listOf(Option("A", "Player (in use)"), Option("B", "Kid")),
            profile = "A",
            rows = listOf(
                SaveRow("0:a", ZELDA, "0100F2C0115B6000", "Dec 20", "12.4 MB", card = false),
                SaveRow("0:b", "Super Mario Odyssey", "0100000000010000", "Dec 18", "1.8 MB", card = false),
                SaveRow("0:c", "Xenoblade Chronicles 3", "010074F013262000", "Nov 2", "164.0 MB", card = false),
                SaveRow("0:d", "Pokémon Legends: Arceus", "01001F5010DFA000", "Sep 14, 2025", "856 KB", card = false),
                SaveRow("0:e", "Metroid Dread", "010093801237C000", "Aug 30, 2025", "312 KB", card = false),
            ),
        ),
    ),
)

private val melon = EmulatorUi(
    Phase.READY,
    subtitle = "2 folders",
    notes = listOf(
        "Games started from a frontend such as ES-DE save in melonDS's private folder when their ROM folder isn't added in " +
            "melonDS. SaveSwap needs Shizuku to see those.",
    ),
    groups = listOf(
        RootGroup(
            "/storage/emulated/0/ROMs/nds",
            heading = true,
            profiles = emptyList(),
            profile = null,
            rows = listOf(
                SaveRow("0:a", "Pokemon - Platinum (USA)", "Pokemon - Platinum (USA)", "Dec 21", "512 KB", card = false),
                SaveRow("0:b", "Mario Kart DS (USA)", "Mario Kart DS (USA)", "Nov 30", "8 KB", card = false),
            ),
        ),
        RootGroup(
            "/storage/9C33-6BBD/ROMs/nds",
            heading = true,
            profiles = emptyList(),
            profile = null,
            rows = listOf(SaveRow("1:a", "Chrono Trigger (USA)", "Chrono Trigger (USA)", "Oct 3", "64 KB", card = false)),
        ),
    ),
)

private val duck = EmulatorUi(
    Phase.READY,
    subtitle = "/storage/emulated/0/DuckStation",
    readOnly = true,
    groups = listOf(
        RootGroup(
            "/storage/emulated/0/DuckStation",
            heading = false,
            profiles = emptyList(),
            profile = null,
            rows = listOf(
                SaveRow("0:a", "shared_card_1", "shared_card_1", "Dec 12", "128 KB", card = true),
                SaveRow("0:b", "Crash Bandicoot (USA)", "Crash Bandicoot (USA)", "Dec 2", "128 KB", card = false),
                SaveRow("0:c", "Final Fantasy VII (USA) (Disc 1)", "Final Fantasy VII (USA) (Disc 1)", "Oct 9", "128 KB", card = false),
            ),
        ),
    ),
)

private val ppsspp = EmulatorUi(
    Phase.READY,
    subtitle = "/storage/emulated/0/Android/data/org.ppsspp.ppsspp/files",
    groups = listOf(RootGroup("/storage/emulated/0/Android/data/org.ppsspp.ppsspp/files", false, emptyList(), null, emptyList())),
)

@Composable
private fun Emulator(name: String, ui: EmulatorUi) {
    ShellFrame(
        title = name,
        subtitle = ui.subtitle,
        selected = Section.EMULATORS,
        onSelect = {},
        onBack = {},
        actions = { if (ui.readOnly) ReadOnlyChip(Modifier.padding(end = 16.dp)) },
    ) {
        EmulatorScreen(name, ui, rememberLazyListState(), remember { FocusMemory() }, onOpen = {}, onAdd = {}, onProfile = { _, _ -> }, onRetry = {})
    }
}
