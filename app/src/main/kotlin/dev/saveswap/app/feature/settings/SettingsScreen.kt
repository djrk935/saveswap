package dev.saveswap.app.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.feature.home.shizukuLabel
import dev.saveswap.app.feature.home.shizukuStep
import dev.saveswap.app.feature.home.showWholeOnFocus
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ConfirmDialog
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.StockChip
import dev.saveswap.app.ui.components.SystemCode
import dev.saveswap.app.ui.components.ToggleRow
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus

/** Everything Settings shows. */
data class SettingsUi(
    val allFiles: Boolean,
    val shizuku: ShizukuAccess.State,
    /** Shizuku's own app is installed, so it can be opened to start it. */
    val canOpenShizuku: Boolean,
    /** Prefs.allowUnverifiedWrites (design rule 8). */
    val unchecked: Boolean,
    val kept: List<Kept>,
    val version: String,
    /** Where SaveSwap keeps its files: "/storage/emulated/0/SaveSwap". */
    val files: String,
)

/** The one Shizuku button that applies now, if any. */
private enum class ShizukuStep { ALLOW, OPEN }

private fun shizukuButton(ui: SettingsUi): ShizukuStep? = when {
    ui.shizuku == ShizukuAccess.State.NO_PERMISSION -> ShizukuStep.ALLOW
    ui.shizuku == ShizukuAccess.State.NOT_RUNNING && ui.canOpenShizuku -> ShizukuStep.OPEN
    else -> null
}

/**
 * Settings: access (All files, Shizuku), the unchecked-routes switch, the folders and grants SaveSwap keeps, and
 * about. [ui] is null while it is first read; [error] says why it couldn't be.
 */
@Composable
fun SettingsScreen(
    ui: SettingsUi?,
    error: String?,
    list: LazyListState,
    focus: FocusMemory,
    onAllFiles: () -> Unit,
    onAllowShizuku: () -> Unit,
    onOpenShizuku: () -> Unit,
    onUnchecked: (Boolean) -> Unit,
    onRemove: (Kept) -> Unit,
    onLicence: (Licence) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        ui != null -> SettingsList(ui, list, focus, onAllFiles, onAllowShizuku, onOpenShizuku, onUnchecked, onRemove, onLicence)
        error != null -> EmptyState(
            "Couldn't read the settings",
            body = error,
            icon = Ic.error,
            action = { PrimaryButton("Try again", onRetry, Modifier.initialFocus(), icon = Ic.refresh) },
        )
        else -> Loading("Reading settings…")
    }
}

@Composable
private fun SettingsList(
    ui: SettingsUi,
    list: LazyListState,
    focus: FocusMemory,
    onAllFiles: () -> Unit,
    onAllowShizuku: () -> Unit,
    onOpenShizuku: () -> Unit,
    onUnchecked: (Boolean) -> Unit,
    onRemove: (Kept) -> Unit,
    onLicence: (Licence) -> Unit,
) {
    val step = shizukuButton(ui)
    // The D-pad starts on the first thing to do, else at the top.
    val first = if (ui.allFiles && step != null) "shizuku" else "all-files"
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(RowGap),
    ) {
        item(key = "h-access") { GroupHeading("Access") }
        item(key = "all-files") {
            AccessBlock(
                "All files access",
                Modifier.focusSlot(focus, "all-files", first == "all-files"),
                body = "SaveSwap backs up every save before it changes it, in SaveSwap/Backups, and exports saves to " +
                    "SaveSwap/Exports. Both need All files access.",
                state = { if (ui.allFiles) QuietState("On") else StockChip("Off", Tone.BLUE, icon = Ic.key) },
                action = if (ui.allFiles) null else { { slot -> PrimaryButton("Turn on", onAllFiles, slot, icon = Ic.open) } },
            )
        }
        item(key = "shizuku") {
            AccessBlock(
                "Shizuku",
                Modifier.focusSlot(focus, "shizuku", first == "shizuku"),
                body = "Shizuku lets SaveSwap reach emulators that keep their saves in Android/data, and close an " +
                    "emulator before a write. " + shizukuStep(ui.shizuku),
                state = {
                    if (ui.shizuku == ShizukuAccess.State.READY) {
                        QuietState(shizukuLabel(ui.shizuku))
                    } else {
                        StockChip(shizukuLabel(ui.shizuku), Tone.BLUE, icon = Ic.key)
                    }
                },
                action = when (step) {
                    ShizukuStep.ALLOW -> { { slot -> SecondaryButton("Allow SaveSwap", onAllowShizuku, slot, icon = Ic.key) } }
                    ShizukuStep.OPEN -> { { slot -> SecondaryButton("Open Shizuku", onOpenShizuku, slot, icon = Ic.open) } }
                    null -> null
                },
            )
        }
        item(key = "h-writes") { GroupHeading("Writes") }
        item(key = "unchecked") {
            ToggleRow(
                "Write through unchecked routes",
                checked = ui.unchecked,
                onCheckedChange = onUnchecked,
                modifier = Modifier.focusSlot(focus, "unchecked", first = false),
                supporting = "Where SaveSwap hasn't been checked on a Thor yet, it only reads and exports. Turn this on " +
                    "to test those emulators: every write is still backed up first and can be undone.",
            )
        }
        item(key = "h-kept") { GroupHeading("Folders and grants") }
        if (ui.kept.isEmpty()) {
            item(key = "kept-none") {
                ListRow(
                    "Nothing kept yet",
                    onClick = null,
                    supporting = "Folders you pick and grants you give on Emulators show up here.",
                )
            }
        } else {
            items(ui.kept, key = { it.id }) { kept ->
                ListRow(
                    kept.name,
                    onClick = null,
                    modifier = Modifier.showWholeOnFocus(),
                    supporting = when (kept) {
                        is Kept.Folder -> "Picked folder · ${kept.path}"
                        is Kept.Grant -> "Folder grant · ${kept.authority}"
                    },
                    leading = kept.code?.let { code -> @Composable { SystemCode(code) } },
                    trailing = { SecondaryButton("Remove", { onRemove(kept) }, Modifier.focusSlot(focus, kept.id, first = false)) },
                )
            }
        }
        item(key = "h-about") { GroupHeading("About") }
        // About's text rows take focus too, so the D-pad scrolls through every line of it.
        item(key = "version") {
            ListRow("Version", onClick = null, Modifier.focusSlot(focus, "version", first = false), trailing = { Meta(ui.version) }, focusable = true)
        }
        item(key = "files") {
            ListRow(
                "SaveSwap's files",
                onClick = null,
                Modifier.focusSlot(focus, "files", first = false),
                supporting = "${ui.files}, with Backups, Exports and history.json",
                focusable = true,
            )
        }
        item(key = "internet") {
            ListRow(
                "No internet permission",
                onClick = null,
                Modifier.focusSlot(focus, "internet", first = false),
                supporting = "Nothing SaveSwap does leaves this Thor.",
                focusable = true,
            )
        }
        items(Licence.entries, key = { it.name }) { licence ->
            ListRow(
                licence.title,
                onClick = { onLicence(licence) },
                modifier = Modifier.focusSlot(focus, licence.name, first = false),
                supporting = "${licence.what} · ${licence.licence}",
            )
        }
    }
}

/**
 * One kind of access: what it is, whether it is on, what it is for, and the one step that turns it on. [slot] goes
 * on that step's button, or on the block itself when there is none, so the D-pad can always scroll back up to it.
 */
@Composable
private fun AccessBlock(
    title: String,
    slot: Modifier,
    body: String,
    state: @Composable () -> Unit,
    action: (@Composable (Modifier) -> Unit)?,
) {
    val reach = if (action == null) slot.focusRing().focusable() else Modifier.showWholeOnFocus()
    Surface(reach.fillMaxWidth(), shape = Corner, color = Palette.Surface1, contentColor = Palette.Ink) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                state()
            }
            Text(body, Modifier.widthIn(max = 640.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
            if (action != null) Box(Modifier.padding(top = 6.dp)) { action(slot) }
        }
    }
}

/** A state that needs nothing: a green dot and a word, quiet like a Ready row. */
@Composable
private fun QuietState(text: String) {
    Row(Modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(Palette.Green, CircleShape))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.Ink2)
    }
}

/** A question Settings asks before it changes something. */
sealed interface SettingsDialog {
    /** Before writes through unchecked routes are allowed (design rule 8). */
    data object Unchecked : SettingsDialog

    /** Before a folder or grant is removed. */
    data class Remove(val kept: Kept) : SettingsDialog
}

@Composable
fun SettingsDialogs(dialog: SettingsDialog, onTurnOnUnchecked: () -> Unit, onRemove: (Kept) -> Unit, onDismiss: () -> Unit) {
    when (dialog) {
        SettingsDialog.Unchecked -> ConfirmDialog(
            "Write through unchecked routes?",
            "Routes not yet checked on a Thor may behave unexpectedly. Every write is still backed up first and can be undone.",
            confirm = "Turn on",
            dismiss = "Keep off",
            onConfirm = onTurnOnUnchecked,
            onDismiss = onDismiss,
            danger = true,
        )
        is SettingsDialog.Remove -> {
            val (title, body) = removeText(dialog.kept)
            ConfirmDialog(title, body, confirm = "Remove", dismiss = "Keep", onConfirm = { onRemove(dialog.kept) }, onDismiss = onDismiss, danger = true)
        }
    }
}
