package dev.saveswap.app.feature.backups

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.SaveSwapTheme
import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.BackupManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Backups at both Thor sizes: the list and its states, and one backup's screen with Restore and Delete. */
class BackupsShots : ShotTest() {
    @Test
    fun list() = shoot("backups-list") { List(listed) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun listLargestText() = shoot("backups-list-largest-text") { List(listed) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun listLarge() = shoot("backups-list") { List(listed) }

    /** The D-pad starts on the newest backup. */
    @Test
    fun listFocus() = shoot("backups-list-focus", keyboard = true, act = {
        compose.onNode(hasText(ZELDA) and hasClickAction()).requestFocus()
        compose.onNode(hasText(ZELDA) and hasClickAction()).assertIsFocused()
    }) { List(listed) }

    /** A long game title takes a second line instead of being cut. */
    @Test
    fun listTitleTakesTwoLines() {
        compose.setContent { SaveSwapTheme { List(listed) } }
        val layouts = mutableListOf<TextLayoutResult>()
        val title = compose.onNodeWithText(ZELDA, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        assertTrue(title.action?.invoke(layouts) == true)
        val layout = layouts.single()
        assertEquals(2, layout.lineCount)
        assertFalse(layout.isLineEllipsized(1))
    }

    @Test
    fun loading() = shoot("backups-loading") { List(BackupsUi()) }

    @Test
    fun empty() = shoot("backups-empty") { List(BackupsUi(loading = false)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun emptyLarge() = shoot("backups-empty") { List(BackupsUi(loading = false)) }

    /** Without All files access SaveSwap can't see the folder: the step that turns it on. */
    @Test
    fun noAccess() = shoot("backups-no-access", keyboard = true) { List(BackupsUi(access = false, loading = false)) }

    @Test
    fun error() = shoot("backups-error") { List(BackupsUi(loading = false, error = "/storage/emulated/0/SaveSwap/Backups: Permission denied")) }

    @Test
    fun detail() = shoot("backup-detail") { Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN))) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun detailLarge() = shoot("backup-detail") { Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN))) }

    /** The D-pad starts on Restore. */
    @Test
    fun detailFocus() = shoot("backup-detail-focus", keyboard = true, act = {
        compose.onNode(hasText("Restore") and hasClickAction()).requestFocus()
        compose.onNode(hasText("Restore") and hasClickAction()).assertIsFocused()
    }) { Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN))) }

    /** A long Switch path in the facts breaks only after a "/", never inside a folder. */
    @Test
    fun detailSwitchPath() = shoot("backup-detail-switch-path", act = {
        val paths = compose.onAllNodes(
            hasText("/", substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        var wrapped = 0
        paths.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            val layout = layouts.single()
            val text = layout.layoutInput.text.text
            if (layout.lineCount > 1) wrapped++
            for (line in 0 until layout.lineCount - 1) assertTrue("$text breaks inside a folder", text[layout.getLineEnd(line) - 1] in "/\u200B ")
        }
        assertTrue(wrapped > 0)
    }) { Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN))) }

    /** While another change is written Restore and Delete wait, and the D-pad moves from Restore to the facts and back. */
    @Test
    fun detailWhileWriting() {
        var writing by mutableStateOf(false)
        shoot("backup-detail-writing", keyboard = true, act = {
            val restore = compose.onNode(hasText("Restore") and hasClickAction())
            restore.assertIsFocused()
            writing = true
            compose.waitForIdle()
            restore.assertIsNotEnabled()
            compose.onNode(hasText("Delete") and hasClickAction()).assertIsNotEnabled()
            compose.onNode(isFocused()).assert(hasAnyDescendant(hasText("Taken before")))
            writing = false
            compose.waitForIdle()
            restore.assertIsFocused()
            writing = true
        }) { Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN), writing = writing)) }
    }

    /** Eden's other build is installed, not the one the backup came from. */
    @Test
    fun uninstalled() = shoot("backup-detail-uninstalled") {
        Detail(zelda, backupUi(zelda, BEFORE, installed = false, installedKeys = listOf("eden@dev.eden.eden_emulator.nightly")))
    }

    /** Delete comes after the facts, and focus never starts on it: without Restore, it starts on the facts. */
    @Test
    fun uninstalledFocus() = shoot("backup-detail-uninstalled-focus", keyboard = true, act = {
        val delete = compose.onNode(hasText("Delete") and hasClickAction())
        delete.assertIsNotFocused()
        compose.onNode(isFocused()).assert(hasAnyDescendant(hasText("Taken before")))
        assertTrue(delete.getUnclippedBoundsInRoot().top >= compose.onNodeWithText("Taken before").getUnclippedBoundsInRoot().bottom)
    }) {
        Detail(zelda, backupUi(zelda, BEFORE, installed = false, installedKeys = listOf("eden@dev.eden.eden_emulator.nightly")))
    }

    @Test
    fun preparing() = shoot("backup-detail-preparing") {
        Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN), preparing = true))
    }

    @Test
    fun unreadable() = shoot("backup-detail-unreadable", keyboard = true) { Detail(broken, backupUi(broken, null, installed = false, installedKeys = emptyList())) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun unreadableLarge() = shoot("backup-detail-unreadable") { Detail(broken, backupUi(broken, null, installed = false, installedKeys = emptyList())) }

    @Test
    fun added() = shoot("backup-detail-add") {
        Detail(added, backupUi(added, "Adding the save from ULUS10041.zip", installed = true, installedKeys = listOf("ppsspp@org.ppsspp.ppsspp")))
    }

    /** Delete asks first, starting on Keep backup; the shot holds only the dialog. */
    @Test
    fun delete() = shoot("backup-delete", keyboard = true) {
        Detail(zelda, backupUi(zelda, BEFORE, installed = true, installedKeys = listOf(EDEN), askDelete = true))
    }
}

private const val EDEN = "eden@dev.eden.eden_emulator"
private const val ZELDA = "The Legend of Zelda: Tears of the Kingdom"
private const val BEFORE = "Replacing it with 0100F2C0115B6000.zip"
private val zone: ZoneId = ZoneId.systemDefault()

/** A manifest time as the device writes it: its own clock, with its zone's offset. */
private fun at(local: String): String = LocalDateTime.parse(local).atZone(zone).toOffsetDateTime().toString()

private fun manifest(
    emulatorId: String,
    unitPath: String,
    gameKey: String?,
    time: String,
    kind: UnitKind = UnitKind.FOLDER,
    existed: Boolean = true,
    scope: BackupScope = BackupScope.WHOLE_UNIT,
) = BackupManifest(1, emulatorId, unitPath, kind, scope, existed, gameKey, at(time), "source.zip", emptyList(), emptyList(), emptyList(), emptyList())

/** A listed backup, named and dated the way BackupsModel reads it. */
private fun item(folder: String, unitId: String, name: String, manifest: BackupManifest?, emulator: String, size: Long, nickname: String? = null, problem: String? = null): Listed {
    val path = "Backups/$folder/$unitId/$name"
    val info = BackupInfo(File("/storage/emulated/0/SaveSwap/$path"), path, folder, unitId, manifest, problem)
    return Listed(info, emulator, gameTitle(info) { nickname }, size, takenAt(info, zone) { 0L })
}

private val zelda = item(
    "eden_dev.eden.eden_emulator", "0100F2C0115B6000-1a2b3c4d", "2026-12-25_21-14-03.zip",
    manifest(EDEN, "nand/user/save/0000000000000000/7B1A2C3D4E5F60718293A4B5C6D7E8F9/0100F2C0115B6000", "0100F2C0115B6000", "2026-12-25T21:14:03"),
    "Eden", 13_002_342, nickname = ZELDA,
)

private val added = item(
    "ppsspp_org.ppsspp.ppsspp", "ULUS10041DATA00-77aa88bb", "2026-12-23_19-02-44.zip",
    manifest("ppsspp@org.ppsspp.ppsspp", "PSP/SAVEDATA/ULUS10041DATA00", "ULUS10041DATA00", "2026-12-23T19:02:44", existed = false),
    "PPSSPP", 412,
)

private val broken = item(
    "dolphin", "GALE01-0f1e2d3c", "2026-12-01_10-00-00.zip", null, "Dolphin", 4_194_304,
    problem = "The manifest in 2026-12-01_10-00-00.zip can't be read: Unexpected end of input",
)

private val listed = BackupsUi(
    loading = false,
    groups = groupsOf(
        listOf(
            zelda,
            item(
                "eden_dev.eden.eden_emulator", "0100152000022000-3c4d5e6f", "2026-12-24_09-02-10.zip",
                manifest(EDEN, "nand/user/save/0000000000000000/7B1A2C3D4E5F60718293A4B5C6D7E8F9/0100152000022000", "0100152000022000", "2026-12-24T09:02:10"),
                "Eden", 1_153_434, nickname = "Mario Kart 8 Deluxe",
            ),
            added,
            broken,
            item(
                "azahar_org.azahar_emu.azahar", "0004000000055D00-9a8b7c6d", "2026-11-30_18-40-55.zip",
                manifest(
                    "azahar@org.azahar_emu.azahar",
                    "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/title/00040000/00055d00/data/00000001",
                    "0004000000055D00",
                    "2026-11-30T18:40:55",
                ),
                "Azahar", 524_288, nickname = "Pokémon X",
            ),
            item(
                "duckstation", "Final_Fantasy_VII__USA___Disc_1_-2b3c4d5e", "2025-10-03_22-31-07.zip",
                manifest("duckstation", "memcards/Final Fantasy VII (USA) (Disc 1)_1.mcd", "Final Fantasy VII (USA) (Disc 1)", "2025-10-03T22:31:07", kind = UnitKind.FILE),
                "DuckStation", 131_072,
            ),
        ),
    ),
)

@Composable
private fun List(state: BackupsUi) {
    val subtitle = state.count.takeIf { it > 0 }?.let { "$it backups in SaveSwap/Backups" }
    ShellFrame(title = "Backups", subtitle = subtitle, selected = Section.BACKUPS, onSelect = {}, onBack = null) {
        BackupsScreen(state, rememberLazyListState(), remember { FocusMemory() }, onOpen = {}, onAllowAccess = {}, onRetry = {})
    }
}

@Composable
private fun Detail(item: Listed, state: BackupUi) {
    ShellFrame(title = item.game, subtitle = item.emulator, selected = Section.BACKUPS, onSelect = {}, onBack = {}) {
        BackupScreen(state, object : BackupActions {})
    }
}
