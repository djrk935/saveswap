package dev.saveswap.app.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusEvent
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ConfirmDialog
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.QuietButton
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.StatusChip
import dev.saveswap.app.ui.components.Stub
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.SystemCode
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus
import kotlinx.coroutines.launch

/** One installed emulator as its row shows it: always code, name, app label, status, then the save count. */
data class EmulatorRow(
    /** InstalledEmulator.key. */
    val key: String,
    /** The boxed system code: "NSW", "GC·WII". */
    val code: String,
    val name: String,
    /** The app's own launcher label. */
    val appLabel: String,
    val status: Status,
    /** "14 saves", or blank so the column keeps its place. */
    val count: String,
)

/** Everything the Emulators screen shows. */
data class HomeUi(
    val loading: Boolean = true,
    /** Why the emulators couldn't be read, shown when there is no list. */
    val error: String? = null,
    val rows: List<EmulatorRow> = emptyList(),
    /** The newest backup, or null when there is none. */
    val newest: StubInfo? = null,
    /** Without All files access nothing can be backed up, so nothing is written. */
    val allFilesOff: Boolean = false,
)

/**
 * The Emulators screen (the brief's first viewport): the newest backup stub, then every installed emulator with its
 * status and save count. A on a row runs [onRow] with the row's key; the model decides what that does.
 */
@Composable
fun HomeScreen(
    ui: HomeUi,
    list: LazyListState,
    focus: FocusMemory,
    onRow: (String) -> Unit,
    onBackups: () -> Unit,
    onAllFiles: () -> Unit,
    onRefresh: () -> Unit,
) {
    when {
        ui.rows.isNotEmpty() -> EmulatorList(ui, list, focus, onRow, onBackups, onAllFiles)
        ui.loading -> Loading("Looking for emulators…")
        ui.error != null -> EmptyState(
            "Couldn't list your emulators",
            body = ui.error,
            icon = Ic.error,
            action = { PrimaryButton("Try again", onRefresh, Modifier.initialFocus(), icon = Ic.refresh) },
        )
        else -> EmptyState(
            "No emulators found",
            body = "SaveSwap looks for Switch, 3DS, DS, Wii U, GameCube, Wii, PS1, PS2, PS3, PSP and Vita emulators, " +
                "RetroArch, and the PC-game apps GameHub Lite and Winlator. Install one, then refresh.",
            icon = Ic.emulators,
            action = { PrimaryButton("Refresh", onRefresh, Modifier.initialFocus(), icon = Ic.refresh) },
        )
    }
}

@Composable
private fun EmulatorList(
    ui: HomeUi,
    list: LazyListState,
    focus: FocusMemory,
    onRow: (String) -> Unit,
    onBackups: () -> Unit,
    onAllFiles: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(RowGap),
    ) {
        ui.newest?.let { stub ->
            item(key = "newest") {
                Stub(stub, Modifier.padding(bottom = RowGap).focusSlot(focus, "newest", first = false), onClick = onBackups)
            }
        }
        if (ui.allFilesOff) {
            item(key = "all-files") {
                Notice(
                    "SaveSwap needs All files access",
                    Modifier.padding(bottom = RowGap).showWholeOnFocus(),
                    body = "SaveSwap backs up every save before it changes it, in SaveSwap/Backups, and needs All files " +
                        "access for that.",
                    tone = Tone.BLUE,
                    action = { PrimaryButton("Turn on", onAllFiles, icon = Ic.open) },
                )
            }
        }
        itemsIndexed(ui.rows, key = { _, row -> row.key }) { i, row ->
            ListRow(
                row.name,
                onClick = { onRow(row.key) },
                modifier = Modifier.focusSlot(focus, row.key, first = i == 0),
                supporting = row.appLabel,
                leading = { SystemCode(row.code) },
                trailing = {
                    StatusChip(row.status)
                    Meta(row.count)
                },
            )
        }
    }
}

/** When a button inside takes D-pad focus, scrolls the whole block into view, so the text above the button shows. */
internal fun Modifier.showWholeOnFocus(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    bringIntoViewRequester(requester).onFocusEvent { if (it.hasFocus) scope.launch { requester.bringIntoView() } }
}

/** A question or an explanation a row opens. */
sealed interface HomeDialog {
    /** [name] needs Shizuku: what it is for, how to start it, and the step for [state]. */
    data class Shizuku(val name: String, val state: ShizukuAccess.State, val canOpen: Boolean) : HomeDialog

    /** Before the folder picker opens for [key]: which folder to pick. */
    data class PickFolder(val key: String, val name: String, val text: String) : HomeDialog

    /** A locked or unsupported emulator and its workaround. */
    data class Explain(val title: String, val body: String) : HomeDialog
}

@Composable
fun HomeDialogs(
    dialog: HomeDialog,
    onDismiss: () -> Unit,
    onAllowShizuku: () -> Unit,
    onOpenShizuku: () -> Unit,
    onPickFolder: (String) -> Unit,
) {
    when (dialog) {
        is HomeDialog.Shizuku -> {
            val title = "${dialog.name} needs Shizuku"
            val body = shizukuWhy(dialog.name, dialog.state)
            when {
                dialog.state == ShizukuAccess.State.NO_PERMISSION ->
                    ConfirmDialog(title, body, "Allow SaveSwap", "Close", onAllowShizuku, onDismiss)
                dialog.state == ShizukuAccess.State.NOT_RUNNING && dialog.canOpen ->
                    ConfirmDialog(title, body, "Open Shizuku", "Close", onOpenShizuku, onDismiss)
                else -> InfoDialog(title, body, onDismiss)
            }
        }
        is HomeDialog.PickFolder ->
            ConfirmDialog("Pick ${dialog.name}'s folder", dialog.text, "Pick folder", "Cancel", { onPickFolder(dialog.key) }, onDismiss)
        is HomeDialog.Explain -> InfoDialog(dialog.title, dialog.body, onDismiss)
    }
}

/** A dialog that only explains: one way out, focused so A or B closes it. */
@Composable
private fun InfoDialog(title: String, body: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { QuietButton("Close", onDismiss, Modifier.initialFocus()) },
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        shape = Corner,
        containerColor = Palette.Surface2,
        titleContentColor = Palette.Ink,
        textContentColor = Palette.Ink2,
    )
}
