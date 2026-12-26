package dev.saveswap.app.feature.backups

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.saveswap.app.feature.apply.BusyButton
import dev.saveswap.app.feature.apply.lead
import dev.saveswap.app.feature.apply.sentence
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ConfirmDialog
import dev.saveswap.app.ui.components.DangerButton
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.Facts
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.Stub
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.TicketType
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus

/** Fixed columns, so serials, dates and sizes line up down the list. */
private val SerialWidth = 48.dp
private val DateWidth = 100.dp

/**
 * Every backup in SaveSwap/Backups, newest first, grouped by emulator. Each row: the serial, the game, the save's
 * path, then the date and size. Without All files access, the step that turns it on.
 */
@Composable
fun BackupsScreen(
    state: BackupsUi,
    listState: LazyListState,
    memory: FocusMemory,
    onOpen: (String) -> Unit,
    onAllowAccess: () -> Unit,
    onRetry: () -> Unit,
) {
    when {
        !state.access -> ScreenColumn {
            Notice(
                "Backups live in SaveSwap/Backups",
                body = "Turn on All files access so SaveSwap can read them. They stay on this Thor even if SaveSwap is uninstalled.",
                tone = Tone.BLUE,
                action = { PrimaryButton("Turn on", onAllowAccess, Modifier.initialFocus(), icon = Ic.key) },
            )
        }
        state.loading -> Loading("Reading SaveSwap/Backups")
        state.error != null -> ScreenColumn {
            Notice(
                "Can't read SaveSwap/Backups",
                body = "${sentence(state.error)} Check that SaveSwap still has All files access, then try again.",
                tone = Tone.RED,
                action = { SecondaryButton("Try again", onRetry, Modifier.initialFocus(), icon = Ic.refresh) },
            )
        }
        state.groups.isEmpty() -> EmptyState(
            "No backups yet",
            body = "SaveSwap makes one before every change to a save, so each change can be undone.",
            icon = Ic.backups,
        )
        else -> {
            val first = state.groups.first().rows.first().key
            LazyColumn(state = listState, contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
                state.groups.forEach { group ->
                    item(key = "group:${group.id}") { GroupHeading(group.name) }
                    items(group.rows, key = { it.key }) { row ->
                        ListRow(
                            row.title,
                            onClick = { onOpen(row.key) },
                            modifier = Modifier.focusSlot(memory, row.key, first = row.key == first),
                            supporting = row.supporting,
                            leading = {
                                // A floor, not a fixed width: at the largest font size "21:14" is wider than 48 dp and would be cut.
                                Text(row.serial, Modifier.widthIn(min = SerialWidth), style = TicketType.serialSmall, color = Palette.Ink, maxLines = 1)
                            },
                            trailing = {
                                Meta(row.date, width = DateWidth)
                                Meta(row.size)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** What one backup's controls do. No-op defaults, for screenshot tests. */
interface BackupActions {
    fun restore() {}

    fun startDelete() {}

    fun cancelDelete() {}

    fun confirmDelete() {}
}

/**
 * One backup: its stub, Restore and Delete, then its facts. The facts sit below the last button, so the block takes
 * focus, which lets the D-pad scroll to it.
 */
@Composable
fun BackupScreen(state: BackupUi, on: BackupActions) {
    ScreenColumn {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Stub(state.stub, Modifier.widthIn(max = 320.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.preparing) {
                        BusyButton("Restore")
                    } else {
                        PrimaryButton("Restore", on::restore, Modifier.lead(state.canRestore), icon = Ic.restore, enabled = state.canRestore)
                    }
                    DangerButton("Delete", on::startDelete, icon = Ic.delete)
                }
                state.restoreNote?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Ink2, textAlign = TextAlign.End)
                }
            }
        }
        state.notice?.let { Notice(it.title, body = it.body, tone = if (it.error) Tone.RED else Tone.NEUTRAL) }
        // Without Restore, focus starts on the facts: never on Delete.
        Facts(state.facts, Modifier.lead(!state.canRestore).focusRing().focusable(), labelWidth = 112.dp)
    }
    if (state.askDelete) {
        ConfirmDialog(
            title = "Delete this backup?",
            body = state.deleteBody,
            confirm = "Delete backup",
            dismiss = "Keep backup",
            onConfirm = on::confirmDelete,
            onDismiss = on::cancelDelete,
            danger = true,
        )
    }
}
