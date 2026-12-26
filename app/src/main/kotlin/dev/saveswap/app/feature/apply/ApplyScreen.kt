package dev.saveswap.app.feature.apply

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ConfirmDialog
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.QuietButton
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.Ticket
import dev.saveswap.app.ui.components.ToggleKind
import dev.saveswap.app.ui.components.ToggleRow
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.components.rememberStuckNote
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing

/** What the Apply screen's controls do. Each has a no-op default, so screenshot tests pass `object : ApplyActions {}`. */
interface ApplyActions {
    fun act() {}

    fun cancel() {}

    fun confirmClosed(confirmed: Boolean) {}

    fun closeEmulator() {}

    fun openSettings() {}

    fun done() {}

    fun retry() {}

    fun openBackups() {}

    fun openBackup() {}

    fun confirmSecond() {}

    fun dismissSecond() {}
}

/**
 * The Replace ticket: FROM, TO and the backup stub, then what stands between the user and the write (a block, the
 * emulator-closed check, another change being written, the plan's warnings) and the action; while it runs, the step
 * it is on; after it, the result, with the stub torn off on success, where it opens its backup. [onOpenEmulator] is
 * set when the emulator can be launched.
 */
@Composable
fun ApplyScreen(state: ApplyUi, on: ApplyActions, onOpenEmulator: (() -> Unit)? = null) {
    ScreenColumn {
        // A D-pad stop that scrolls the ticket back into view (731x411); not once torn, where its ring would cross the
        // stub. A torn stub with a backup is a stop of its own that opens it; focus still starts on Done.
        Ticket(
            state.fields,
            state.stub,
            torn = state.torn,
            if (state.torn) Modifier else Modifier.focusRing().focusable(),
            onStubClick = if (state.torn && state.hasBackup) on::openBackup else null,
        )
        when (state.phase) {
            ApplyPhase.PREVIEW -> {
                Warning(state.warning)
                Preview(state, on)
            }
            ApplyPhase.WORKING -> {
                Warning(state.warning)
                Working(state)
            }
            ApplyPhase.RESULT -> state.result?.let { Result(state, it, on, onOpenEmulator) }
        }
        state.result?.let { TextRows("Left in place", it.leftovers) }
        TextRows("Files", state.lines)
    }
    state.askSecond?.let { body ->
        ConfirmDialog(
            title = "${state.action} anyway?",
            body = body,
            confirm = state.action,
            dismiss = "Go back",
            onConfirm = on::confirmSecond,
            onDismiss = on::dismissSecond,
            danger = true,
        )
    }
}

@Composable
private fun Warning(warning: ApplyNotice?) {
    if (warning != null) Notice(warning.title, body = warning.body, tone = Tone.MARIGOLD)
}

@Composable
private fun Preview(state: ApplyUi, on: ApplyActions) {
    val block = state.block
    if (block != null) {
        Notice(
            block.title,
            body = block.body,
            tone = if (block.access) Tone.BLUE else Tone.NEUTRAL,
            icon = if (block.access) Ic.key else Ic.lock,
            action = { SecondaryButton("Open Settings", on::openSettings, Modifier.lead(state.lead == ApplyLead.SETTINGS), icon = Ic.settings) },
        )
    } else {
        ClosedCheck(state, on)
        if (state.busy) {
            // Focusable, so it holds the D-pad while the action is off.
            QuietLine(
                listOfNotNull("Another change is still being written. This one can go ahead when it's done.", rememberStuckNote()).joinToString(" "),
                Modifier.lead(state.lead == ApplyLead.WAIT).focusRing().focusable(),
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Palette.Marigold, trackColor = Palette.Surface2, strokeWidth = 2.dp)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PrimaryButton(state.action, on::act, Modifier.lead(state.lead == ApplyLead.ACTION), icon = state.icon, enabled = state.canAct)
        QuietButton("Cancel", on::cancel)
    }
}

/** Design rule 4, as Shizuku can tell it or the user must confirm it. */
@Composable
private fun ClosedCheck(state: ApplyUi, on: ApplyActions) {
    val emu = state.emulator
    when (state.closed) {
        ClosedState.CHECKING -> QuietLine("Checking whether $emu is running") {
            CircularProgressIndicator(Modifier.size(20.dp), color = Palette.Marigold, trackColor = Palette.Surface2, strokeWidth = 2.dp)
        }
        ClosedState.RUNNING -> Notice(
            "$emu is running",
            body = if (state.closing) {
                "Closing $emu…"
            } else {
                "SaveSwap writes only while $emu is closed. Closing it ends any game running in it, and progress not saved in the game is lost."
            },
            tone = Tone.RED,
            action = { SecondaryButton("Close $emu", on::closeEmulator, Modifier.lead(state.lead == ApplyLead.CLOSE), icon = Ic.stop) },
        )
        ClosedState.ASK -> ToggleRow(
            "$emu is closed",
            checked = state.confirmedClosed,
            onCheckedChange = on::confirmClosed,
            modifier = Modifier.lead(state.lead == ApplyLead.CONFIRM),
            supporting = "SaveSwap can't check without Shizuku. Close $emu from Recents first, so it can't overwrite the new save.",
            kind = ToggleKind.CHECKBOX,
        )
        ClosedState.CLOSED -> QuietLine("$emu is closed") {
            Icon(painterResource(Ic.ready), contentDescription = null, modifier = Modifier.size(20.dp), tint = Palette.Green)
        }
    }
}

@Composable
private fun QuietLine(text: String, modifier: Modifier = Modifier, leading: @Composable () -> Unit) {
    Row(modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        leading()
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
    }
}

@Composable
private fun Working(state: ApplyUi) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BusyButton(stageLabel(state.action, state.stage))
        Text(
            listOfNotNull(
                "SaveSwap is backing up the current save, then writing and checking every file. Keep it open until it's done.",
                rememberStuckNote(),
            ).joinToString(" "),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.Ink2,
        )
    }
}

@Composable
private fun Result(state: ApplyUi, result: ApplyResult, on: ApplyActions, onOpenEmulator: (() -> Unit)?) {
    if (result.success) {
        // Success stays quiet, a green line: the torn stub is the news.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(Ic.ready), contentDescription = null, tint = Palette.Green)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(result.title, style = MaterialTheme.typography.titleSmall, color = Palette.Ink)
                Text(result.body, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
            }
        }
        result.historyNote?.let { Notice("Undo may not find this change", body = it, tone = Tone.MARIGOLD) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton("Done", on::done, Modifier.lead(state.lead == ApplyLead.DONE))
            if (onOpenEmulator != null) SecondaryButton("Open ${state.emulator}", onOpenEmulator, icon = Ic.open)
        }
    } else {
        // The ways out sit beside the words: at 731x411 the ticket, its stub header and Done then fit without scrolling.
        Notice(result.title, body = result.body, tone = Tone.RED, actionBeside = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Done", on::done, Modifier.lead(state.lead == ApplyLead.DONE))
                if (result.canRetry) SecondaryButton("Try again", on::retry, icon = Ic.refresh)
                if (result.openBackups) SecondaryButton("Open Backups", on::openBackups, icon = Ic.backups)
            }
        }
    }
}

/** Text the user reads below the actions, each row reachable with the D-pad so the column scrolls to it. */
@Composable
private fun TextRows(heading: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(RowGap)) {
        GroupHeading(heading)
        lines.forEach { TextRow(it) }
    }
}
