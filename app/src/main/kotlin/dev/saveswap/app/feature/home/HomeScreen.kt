package dev.saveswap.app.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.app.feature.apply.ApplyNotice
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
import dev.saveswap.app.ui.components.SecondaryButton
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
import dev.saveswap.app.ui.theme.showWholeOnFocus

/** One installed emulator as its row shows it: always code, name, a second line, status, then the save count. */
data class EmulatorRow(
    /** InstalledEmulator.key. */
    val key: String,
    /** The boxed system code: "NSW", "GC·WII". */
    val code: String,
    val name: String,
    /** The app's own launcher label when it differs from [name], else how SaveSwap reaches the saves ("Folder grant"). */
    val supporting: String,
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
    /** A change cut short before this start, in words: a notice at the top until the user dismisses it. */
    val cutShort: String? = null,
    /** A change that ended unseen, its screens closed while it ran, and wasn't applied: a notice until dismissed. */
    val lastRun: ApplyNotice? = null,
)

/**
 * The Emulators screen (the brief's first viewport): the newest backup stub, then every installed emulator with its
 * status and save count. A on a row runs [onRow] with the row's key; the model decides what that does. Above them,
 * a change cut short, with [onOpenCutShort] to its backup (when it has one) and [onDismissCutShort], and a change
 * that ended unseen, with [onDismissLastRun]. While a notice shows, the D-pad starts on its first action.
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
    onOpenCutShort: (() -> Unit)? = null,
    onDismissCutShort: () -> Unit = {},
    onDismissLastRun: () -> Unit = {},
) {
    when {
        ui.rows.isNotEmpty() -> EmulatorList(ui, list, focus, onRow, onBackups, onAllFiles, onOpenCutShort, onDismissCutShort, onDismissLastRun)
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
    onOpenCutShort: (() -> Unit)?,
    onDismissCutShort: () -> Unit,
    onDismissLastRun: () -> Unit,
) {
    // A notice leads on the D-pad: focus on a row further down would scroll the notice's words out of view.
    val noticeLeads = ui.cutShort != null || ui.lastRun != null
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(RowGap),
    ) {
        ui.cutShort?.let { body ->
            item(key = "cut-short") {
                Notice(
                    "A change was cut short",
                    Modifier.padding(bottom = RowGap).showWholeOnFocus(),
                    body = body,
                    tone = Tone.MARIGOLD,
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (onOpenCutShort != null) SecondaryButton("Open the backup", onOpenCutShort, Modifier.initialFocus(), icon = Ic.backups)
                            QuietButton("Dismiss", onDismissCutShort, if (onOpenCutShort == null) Modifier.initialFocus() else Modifier)
                        }
                    },
                )
            }
        }
        ui.lastRun?.let { run ->
            item(key = "last-run") {
                Notice(
                    run.title,
                    Modifier.padding(bottom = RowGap).showWholeOnFocus(),
                    body = run.body,
                    tone = Tone.RED,
                    action = { QuietButton("Dismiss", onDismissLastRun, if (ui.cutShort == null) Modifier.initialFocus() else Modifier) },
                )
            }
        }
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
                modifier = Modifier.focusSlot(focus, row.key, first = i == 0 && !noticeLeads),
                supporting = row.supporting,
                leading = { SystemCode(row.code) },
                trailing = {
                    StatusChip(row.status)
                    Meta(row.count)
                },
            )
        }
    }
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
