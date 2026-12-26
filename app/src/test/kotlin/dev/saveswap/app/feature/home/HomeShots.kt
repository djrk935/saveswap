package dev.saveswap.app.feature.home

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.core.catalog.Catalog
import org.junit.Test
import org.robolectric.annotation.Config

/** Emulators, the first viewport, at both Thor sizes: the list, read-only, loading, empty, error, D-pad focus and its dialogs. */
class HomeShots : ShotTest() {
    @Test
    fun list() = shoot("home-list") { Home(Sample.list) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun listLargestText() = shoot("home-list-largest-text") { Home(Sample.list) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun listLarge() = shoot("home-list") { Home(Sample.list) }

    /** The bottom of the list: the count column still lines up. */
    @Test
    fun listEnd() = shoot("home-list-end", act = {
        compose.onNode(hasScrollToKeyAction()).performScrollToKey(Sample.list.rows.last().key)
    }) { Home(Sample.list) }

    @Test
    fun readOnly() = shoot("home-read-only") { Home(Sample.readOnly) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun readOnlyLarge() = shoot("home-read-only") { Home(Sample.readOnly) }

    @Test
    fun loading() = shoot("home-loading") { Home(HomeUi()) }

    @Test
    fun empty() = shoot("home-empty") { Home(HomeUi(loading = false)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun emptyLarge() = shoot("home-empty") { Home(HomeUi(loading = false)) }

    @Test
    fun error() = shoot("home-error") { Home(HomeUi(loading = false, error = "Package manager has died")) }

    /** On the D-pad, focus starts on the first emulator, under the stub. */
    @Test
    fun focus() = shoot("home-focus", keyboard = true, act = {
        compose.onNodeWithText("Azahar").assertIsFocused()
    }) { Home(Sample.list) }

    @Test
    fun shizukuDialog() = shoot("home-dialog-shizuku") {
        HomeDialogs(HomeDialog.Shizuku("NetherSX2", ShizukuAccess.State.NO_PERMISSION, canOpen = true), {}, {}, {}, {})
    }

    @Test
    fun shizukuNotInstalledDialog() = shoot("home-dialog-shizuku-missing") {
        HomeDialogs(HomeDialog.Shizuku("DuckStation", ShizukuAccess.State.NOT_INSTALLED, canOpen = false), {}, {}, {}, {})
    }

    @Test
    fun lockedDialog() = shoot("home-dialog-locked") {
        val text = Catalog.bundled().emulators.first { it.id == "gamehub" }.routes.first().text
        val (title, body) = explainText("GameHub", Status.LOCKED, text)
        HomeDialogs(HomeDialog.Explain(title, body), {}, {}, {}, {})
    }

    @Test
    fun pickFolderDialog() = shoot("home-dialog-pick-folder") {
        val text = Catalog.bundled().emulators.first { it.id == "azahar" }.routes.first().text
        HomeDialogs(HomeDialog.PickFolder("azahar@org.azahar_emu.azahar", "Azahar", pickFolderText("Azahar", text)), {}, {}, {}, {})
    }
}

@Composable
private fun Home(ui: HomeUi) {
    ShellFrame(title = "SaveSwap", subtitle = null, selected = Section.EMULATORS, onSelect = {}, onBack = null) {
        HomeScreen(ui, rememberLazyListState(), remember { FocusMemory() }, {}, {}, {}, {})
    }
}

private object Sample {
    val list = HomeUi(
        loading = false,
        newest = StubInfo("Eden · Zelda: Tears of the Kingdom", serial = "21:14", date = "Dec 25, 2026"),
        rows = listOf(
            EmulatorRow("azahar@org.azahar_emu.azahar", "3DS", "Azahar", "Azahar", Status.READY, "6 saves"),
            EmulatorRow("dolphin", "GC·WII", "Dolphin", "Dolphin", Status.TAP_TO_ALLOW, ""),
            EmulatorRow("duckstation", "PS1", "DuckStation", "DuckStation", Status.NEEDS_SHIZUKU, ""),
            EmulatorRow("eden@dev.eden.eden_emulator", "NSW", "Eden", "Eden", Status.READY, "14 saves"),
            EmulatorRow("gamehub", "PC", "GameHub", "GameHub", Status.LOCKED, ""),
            EmulatorRow("gamehub-lite@gamehub.lite", "PC", "GameHub Lite / BannerHub", "GameHub Lite", Status.READY, ""),
            EmulatorRow("kenji-nx", "NSW", "Kenji-NX", "Kenji-NX", Status.NOT_SUPPORTED, ""),
            EmulatorRow("nethersx2", "PS2", "NetherSX2", "NetherSX2", Status.NEEDS_SHIZUKU, ""),
            EmulatorRow("ppsspp@org.ppsspp.ppssppgold", "PSP", "PPSSPP", "PPSSPP Gold", Status.READY, "23 saves"),
            EmulatorRow("retroarch@com.retroarch.aarch64", "MULTI", "RetroArch", "RetroArch Plus", Status.READY, "1128 saves"),
        ),
    )

    /** All files access is off: no backups, so nothing is written, and no stub. */
    val readOnly = HomeUi(
        loading = false,
        allFilesOff = true,
        rows = listOf(
            EmulatorRow("azahar@org.azahar_emu.azahar", "3DS", "Azahar", "Azahar", Status.TAP_TO_ALLOW, ""),
            EmulatorRow("dolphin", "GC·WII", "Dolphin", "Dolphin", Status.READY, "9 saves"),
            EmulatorRow("duckstation", "PS1", "DuckStation", "DuckStation", Status.NEEDS_SHIZUKU, ""),
            EmulatorRow("eden@dev.eden.eden_emulator", "NSW", "Eden", "Eden", Status.READY, "14 saves"),
            EmulatorRow("gamehub", "PC", "GameHub", "GameHub", Status.LOCKED, ""),
            EmulatorRow("ppsspp@org.ppsspp.ppssppgold", "PSP", "PPSSPP", "PPSSPP Gold", Status.TAP_TO_ALLOW, ""),
        ),
    )
}
