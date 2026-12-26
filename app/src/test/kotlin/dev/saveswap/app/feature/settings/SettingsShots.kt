package dev.saveswap.app.feature.settings

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.pressKey
import dev.saveswap.BuildConfig
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.theme.FocusMemory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

/** Settings and the licences it opens, at both Thor sizes: set up, read-only, loading, error, D-pad focus and its questions. */
class SettingsShots : ShotTest() {
    @Test
    fun ready() = shoot("settings-ready") { Settings(Sample.ready) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun readyLarge() = shoot("settings-ready") { Settings(Sample.ready) }

    @Test
    fun readyKept() = shoot("settings-ready-kept", act = { scrollTo("h-kept") }) { Settings(Sample.ready) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun readyKeptLargestText() = shoot("settings-ready-kept-largest-text", act = { scrollTo("h-kept") }) { Settings(Sample.ready) }

    /** The bottom: about and the licences. */
    @Test
    fun readyAbout() = shoot("settings-ready-about", act = { scrollTo(Licence.entries.last().name) }) { Settings(Sample.ready) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun readyAboutLarge() = shoot("settings-ready-about", act = { scrollTo(Licence.entries.last().name) }) { Settings(Sample.ready) }

    @Test
    fun readOnly() = shoot("settings-read-only") { Settings(Sample.readOnly) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun readOnlyLarge() = shoot("settings-read-only") { Settings(Sample.readOnly) }

    /** Nothing picked or granted yet. */
    @Test
    fun readOnlyKept() = shoot("settings-read-only-kept", act = { scrollTo("kept-none") }) { Settings(Sample.readOnly) }

    /** Shizuku is running and waits for SaveSwap's request; unchecked routes are on. */
    @Test
    fun setup() = shoot("settings-setup") { Settings(Sample.setup) }

    @Test
    fun loading() = shoot("settings-loading") { Settings(null) }

    @Test
    fun error() = shoot("settings-error") { Settings(null, error = "Package manager has died") }

    /** On the D-pad, focus starts on the first thing to do. */
    @Test
    fun focus() = shoot("settings-focus", keyboard = true, act = {
        compose.onNodeWithText("Turn on").assertIsFocused()
    }) { Settings(Sample.readOnly) }

    @Test
    fun focusShizuku() = shoot("settings-focus-shizuku", keyboard = true, act = {
        compose.onNodeWithText("Allow SaveSwap").assertIsFocused()
    }) { Settings(Sample.setup) }

    /** With nothing to do, focus starts on the first block, so the top stays in view. */
    @Test
    fun focusReady() = shoot("settings-focus-ready", keyboard = true, act = {
        compose.onNode(isFocused() and hasAnyDescendant(hasText("All files access"))).assertExists()
    }) { Settings(Sample.ready) }

    /** Back up on the D-pad, a button under text brings its whole block into view, so the text above it shows. */
    @Test
    fun focusBackUp() = shoot("settings-focus-back-up", keyboard = true, act = {
        repeat(4) { press(Key.DirectionDown) }
        repeat(4) { press(Key.DirectionUp) }
        compose.onNodeWithText("Turn on").assertIsFocused()
        val top = compose.onNode(hasScrollToKeyAction()).getUnclippedBoundsInRoot().top
        assertTrue(compose.onNodeWithText("All files access").getUnclippedBoundsInRoot().top >= top)
    }) { Settings(Sample.readOnly) }

    @Test
    fun uncheckedDialog() = shoot("settings-dialog-unchecked") { SettingsDialogs(SettingsDialog.Unchecked, {}, {}, {}) }

    @Test
    fun removeDialog() = shoot("settings-dialog-remove") { SettingsDialogs(SettingsDialog.Remove(Sample.ready.kept[1]), {}, {}, {}) }

    @Test
    fun archivo() = shoot("licence-archivo") { LicencePage(Licence.ARCHIVO) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun archivoLarge() = shoot("licence-archivo") { LicencePage(Licence.ARCHIVO) }

    @Test
    fun symbols() = shoot("licence-symbols") { LicencePage(Licence.SYMBOLS) }

    @Test
    fun licenceFocus() = shoot("licence-focus", keyboard = true, act = {
        compose.onNodeWithText("Copyright 2020 The Archivo Project Authors", substring = true).assertIsFocused()
    }) { LicencePage(Licence.ARCHIVO) }

    @Test
    fun licenceLoading() = shoot("licence-loading") { LicencePage(Licence.SYMBOLS, loaded = false) }

    @Test
    fun licenceError() = shoot("licence-error") { LicencePage(Licence.SYMBOLS, loaded = false, error = "licenses/material-symbols-LICENSE.txt is missing") }

    private fun scrollTo(key: String) {
        compose.onNode(hasScrollToKeyAction()).performScrollToKey(key)
    }

    private fun press(key: Key) {
        compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }
}

@Composable
private fun Settings(ui: SettingsUi?, error: String? = null) {
    ShellFrame(title = "Settings", subtitle = null, selected = Section.SETTINGS, onSelect = {}, onBack = null) {
        SettingsScreen(ui, error, rememberLazyListState(), remember { FocusMemory() }, {}, {}, {}, {}, {}, {}, {})
    }
}

@Composable
private fun LicencePage(licence: Licence, loaded: Boolean = true, error: String? = null) {
    val parts = if (loaded) licenceParts(File("src/main/assets/${licence.asset}").readText()) else null
    ShellFrame(title = licence.title, subtitle = "${licence.what} · ${licence.licence}", selected = Section.SETTINGS, onSelect = {}, onBack = {}) {
        LicenceScreen(parts, error, rememberLazyListState(), remember { FocusMemory() })
    }
}

private object Sample {
    val ready = SettingsUi(
        allFiles = true,
        shizuku = ShizukuAccess.State.READY,
        canOpenShizuku = true,
        unchecked = false,
        kept = listOf(
            Kept.Folder("azahar@org.azahar_emu.azahar", "Azahar", "3DS", "/storage/emulated/0/Emulation/3DS/Azahar"),
            Kept.Grant(
                "content://org.dolphinemu.dolphinemu.user/tree/root",
                "org.dolphinemu.dolphinemu.user",
                read = true,
                write = true,
                name = "Dolphin",
                code = "GC·WII",
            ),
            Kept.Grant(
                "content://dev.eden.eden_emulator.user/tree/root",
                "dev.eden.eden_emulator.user",
                read = true,
                write = true,
                name = "Eden",
                code = "NSW",
            ),
            // A grant no installed emulator claims: named by its provider, with no code.
            Kept.Grant(
                "content://org.example.emulator.user/tree/root",
                "org.example.emulator.user",
                read = true,
                write = false,
                name = "org.example.emulator.user",
                code = null,
            ),
            Kept.Folder("retroarch@com.retroarch.aarch64", "RetroArch", "MULTI", "/storage/1234-ABCD/RetroArch/saves"),
        ),
        version = BuildConfig.VERSION_NAME,
        files = "/storage/emulated/0/SaveSwap",
    )

    /** A first start: no All files access and no Shizuku, so SaveSwap only reads. */
    val readOnly = SettingsUi(
        allFiles = false,
        shizuku = ShizukuAccess.State.NOT_INSTALLED,
        canOpenShizuku = false,
        unchecked = false,
        kept = emptyList(),
        version = BuildConfig.VERSION_NAME,
        files = "/storage/emulated/0/SaveSwap",
    )

    val setup = ready.copy(
        shizuku = ShizukuAccess.State.NO_PERMISSION,
        unchecked = true,
        kept = ready.kept.take(1),
    )
}
