package dev.saveswap.app.feature.emulator

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.locate.AddTargets
import org.junit.Test
import org.robolectric.annotation.Config

/** Add a save at both Thor sizes: the kind and the pick, a pick with its fields, a missing key, a refusal, blocked, waiting, none. */
class AddSaveShots : ShotTest() {
    @Test
    fun start() = shoot("addsave-start") { Add("Dolphin", dolphin) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun startLarge() = shoot("addsave-start") { Add("Dolphin", dolphin) }

    /** The D-pad starts on the pick. */
    @Test
    fun focus() = shoot("addsave-focus", keyboard = true, act = {
        compose.onNodeWithText("Pick a file or zip").requestFocus()
        compose.onNodeWithText("Pick a file or zip").assertIsFocused()
    }) { Add("Dolphin", dolphin) }

    @Test
    fun picked() = shoot("addsave-picked") { Add("Eden", eden) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun pickedLarge() = shoot("addsave-picked") { Add("Eden", eden) }

    /** A pick without a key of its own: the D-pad starts on the missing title ID. */
    @Test
    fun missing() = shoot("addsave-missing", keyboard = true) { Add("Azahar", azahar) }

    @Test
    fun refusal() = shoot("addsave-refusal") { Add("Azahar", refused) }

    /** A refusal leads the D-pad, so Continue further down doesn't scroll it out of view. */
    @Test
    fun refusalFocus() = shoot("addsave-refusal-focus", keyboard = true, act = {
        compose.onNode(isFocused()).assert(hasAnyDescendant(hasText("Can't add save.zip")))
    }) { Add("Azahar", refused) }

    @Test
    fun blocked() = shoot("addsave-blocked") {
        Add(
            "Eden",
            eden.copy(
                pick = null,
                fields = emptyList(),
                block = Block(
                    "SaveSwap backs up every save before it changes it, in SaveSwap/Backups on this Thor. Turn on All files access in Settings first.",
                    access = true,
                ),
            ),
        )
    }

    @Test
    fun deviceOnly() = shoot("addsave-device") { Add("Citron Neo", citron) }

    /** The device-save note leads the D-pad: it changes what most users should do instead. */
    @Test
    fun deviceOnlyFocus() = shoot("addsave-device-focus", keyboard = true, act = {
        compose.onNode(isFocused()).assert(hasAnyDescendant(hasText("Only a device save")))
    }) { Add("Citron Neo", citron) }

    @Test
    fun empty() = shoot("addsave-empty") { Add("Kenji-NX", AddSaveUi(emptyList(), 0, null, null, null, null, emptyList(), null, empty = true)) }

    /** While another change is written the pickers wait, and the D-pad moves from them to the notice and back. */
    @Test
    fun writing() {
        var writing by mutableStateOf(false)
        shoot("addsave-writing", keyboard = true, act = {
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
        }) { Add("Dolphin", dolphin.copy(writing = writing)) }
    }
}

private val catalog = Catalog.bundled()
private val edenRule = addableRules(catalog.emulators.first { it.id == "eden" }.units).single()
private val azaharSave = addableRules(catalog.emulators.first { it.id == "azahar" }.units)[0]
private val device = listOf(Option(AddTargets.EDEN_DEVICE_PROFILE, "Device save"))

private const val NO_PROFILES =
    "SaveSwap can't read Citron Neo's profiles here, so it can only add a device save, which few games use. " +
        "For most games, start the game once on this Thor and save, then use Replace on that save."

private val dolphin = AddSaveUi(
    kinds = listOf("GameCube save (.gci)", "GameCube memory card", "Wii save"),
    kind = 0,
    block = null,
    refusal = null,
    busy = null,
    pick = null,
    fields = emptyList(),
    note = null,
)

private val eden = AddSaveUi(
    kinds = emptyList(),
    kind = 0,
    block = null,
    refusal = null,
    busy = null,
    pick = PickUi("0100F2C0115B6000.zip", "Ryujinx save · 14 files · 12.6 MB"),
    fields = addFields(
        edenRule,
        mapOf("profile" to "A", "key" to "0100F2C0115B6000"),
        listOf(Option("A", "Player"), Option("B", "Kid"), Option(AddTargets.EDEN_DEVICE_PROFILE, "Device save")),
    ),
    note = null,
)

private val azahar = AddSaveUi(
    kinds = listOf("Game save", "Extra data"),
    kind = 0,
    block = null,
    refusal = null,
    busy = null,
    pick = PickUi("save.zip", "3DS save · 2 files · 512 KB"),
    fields = addFields(azaharSave, emptyMap(), emptyList()),
    note = null,
)

private val refused = azahar.copy(
    fields = addFields(azaharSave, mapOf("key" to "0004000000055D00"), emptyList()),
    refusal = Refusal(
        "Can't add save.zip",
        "There's already a save at sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/" +
            "title/00040000/00055d00/data; use Replace instead",
    ),
)

private val citron = eden.copy(fields = addFields(edenRule, mapOf("profile" to AddTargets.EDEN_DEVICE_PROFILE), device), note = NO_PROFILES)

@Composable
private fun Add(emulator: String, ui: AddSaveUi) {
    ShellFrame(title = "Add a save", subtitle = emulator, selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        AddSaveScreen(
            emulator,
            ui,
            onKind = {},
            onPickFile = {},
            onPickFolder = {},
            onPickAnother = {},
            onEdit = {},
            onChoose = { _, _ -> },
            onContinue = {},
            onTurnOn = {},
        )
    }
}
