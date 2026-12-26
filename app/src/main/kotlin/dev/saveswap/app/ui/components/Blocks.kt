package dev.saveswap.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.app.ui.theme.tabular

/** The margins of every screen's body; lists pass it as their content padding. */
val ScreenPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp)

/** The space between list rows: wide enough for the focus ring (5 dp outside a row). */
val RowGap = 8.dp

/** The body of a screen that isn't one list: it scrolls (the D-pad scrolls to what it focuses), with the margins. */
@Composable
fun ScreenColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun ButtonFace(text: String, @DrawableRes icon: Int?) {
    if (icon != null) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
    }
    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
}

private val ButtonPadding = PaddingValues(horizontal = 20.dp)

/** The screen's one main action: marigold stock with black ink. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) {
    Button(
        onClick,
        modifier.focusRing().heightIn(min = 48.dp),
        enabled = enabled,
        shape = Corner,
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Marigold,
            contentColor = Palette.StockInk,
            disabledContainerColor = Palette.Surface3,
            disabledContentColor = Palette.Ink2,
        ),
        contentPadding = ButtonPadding,
    ) { ButtonFace(text, icon) }
}

/** Other actions on a screen (Export, Pick a folder): a dark tonal button. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) {
    FilledTonalButton(
        onClick,
        modifier.focusRing().heightIn(min = 48.dp),
        enabled = enabled,
        shape = Corner,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Palette.Surface3,
            contentColor = Palette.Ink,
            disabledContainerColor = Palette.Surface2,
            disabledContentColor = Palette.Ink2,
        ),
        contentPadding = ButtonPadding,
    ) { ButtonFace(text, icon) }
}

/** The least of the actions (Cancel, Keep backup, Learn more): marigold text, no fill. */
@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) {
    TextButton(onClick, modifier.focusRing().heightIn(min = 48.dp), enabled = enabled, shape = Corner, contentPadding = ButtonPadding) {
        ButtonFace(text, icon)
    }
}

/** An action that destroys something (Delete backup): red stock with black ink. Confirm it with [ConfirmDialog]. */
@Composable
fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) {
    Button(
        onClick,
        modifier.focusRing().heightIn(min = 48.dp),
        enabled = enabled,
        shape = Corner,
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Red,
            contentColor = Palette.StockInk,
            disabledContainerColor = Palette.Surface3,
            disabledContentColor = Palette.Ink2,
        ),
        contentPadding = ButtonPadding,
    ) { ButtonFace(text, icon) }
}

private val Tone.icon: Int
    get() = when (this) {
        Tone.MARIGOLD -> Ic.warning
        Tone.BLUE -> Ic.key
        Tone.GREEN -> Ic.ready
        Tone.RED -> Ic.error
        Tone.NEUTRAL -> Ic.info
    }

/**
 * A block that tells the user something about the screen: why it is read-only, what a step needs, what went
 * wrong and the way out. A tinted container with a leading icon (never a bar down one side), and an optional
 * [action] such as the button that fixes it.
 */
@Composable
fun Notice(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    tone: Tone = Tone.NEUTRAL,
    @DrawableRes icon: Int = tone.icon,
    action: (@Composable () -> Unit)? = null,
) {
    Surface(modifier.fillMaxWidth(), shape = Corner, color = tone.container, contentColor = tone.onContainer) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(icon), contentDescription = null, tint = if (tone == Tone.NEUTRAL) Palette.Ink2 else tone.stock)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = Palette.Ink)
                // A readable measure on the wide screen; at 731 dp the notice is narrower than this anyway.
                if (body != null) Text(body, Modifier.widthIn(max = 640.dp), style = MaterialTheme.typography.bodyMedium)
                if (action != null) Box(Modifier.padding(top = 8.dp)) { action() }
            }
        }
    }
}

/** Work in progress that fills the screen: a marigold spinner and what is happening. */
@Composable
fun Loading(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(Modifier.size(32.dp), color = Palette.Marigold, trackColor = Palette.Surface2)
        Spacer(Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2, textAlign = TextAlign.Center)
    }
}

/** A screen or list with nothing in it: what that means and, through [action], the way to fill it. */
@Composable
fun EmptyState(title: String, modifier: Modifier = Modifier, body: String? = null, @DrawableRes icon: Int? = null, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(32.dp), tint = Palette.Ink2)
        Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Ink, textAlign = TextAlign.Center)
        if (body != null) {
            Text(
                body,
                Modifier.widthIn(max = 480.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Ink2,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) Box(Modifier.padding(top = 8.dp)) { action() }
    }
}

/** Label and value pairs (a game's ids and paths, a backup's manifest), values in tabular figures. */
@Composable
fun Facts(facts: List<Pair<String, String>>, modifier: Modifier = Modifier, labelWidth: Dp = 140.dp) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        facts.forEach { (label, value) ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(label, Modifier.width(labelWidth), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.tabular(), color = Palette.Ink)
            }
        }
    }
}

/** The heading of a group of rows or blocks within a screen. */
@Composable
fun GroupHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = Palette.Ink2)
}

/**
 * A decision that must interrupt. Name both outcomes ("Delete backup" / "Keep backup", never "OK" / "Cancel").
 * With [danger], the confirm button is red and the D-pad starts on [dismiss], so A alone never destroys anything.
 */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirm: String,
    dismiss: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            if (danger) DangerButton(confirm, onConfirm) else PrimaryButton(confirm, onConfirm, Modifier.initialFocus())
        },
        dismissButton = { QuietButton(dismiss, onDismiss, if (danger) Modifier.initialFocus() else Modifier) },
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        shape = Corner,
        containerColor = Palette.Surface2,
        titleContentColor = Palette.Ink,
        textContentColor = Palette.Ink2,
    )
}

/**
 * Asks for one line of text (a nickname, a title ID). [validate] says why the text can't be used, shown under the
 * field once something is typed, or returns null. Done on the keyboard confirms. [onConfirm] gets the text trimmed.
 */
@Composable
fun TextDialog(
    title: String,
    label: String,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    body: String? = null,
    confirm: String = "Save",
    dismiss: String = "Cancel",
    validate: (String) -> String? = { null },
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val problem = validate(text.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { PrimaryButton(confirm, { onConfirm(text.trim()) }, enabled = problem == null) },
        dismissButton = { QuietButton(dismiss, onDismiss) },
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().initialFocus(),
                    label = { Text(label) },
                    supportingText = problem?.takeIf { text.isNotBlank() }?.let { { Text(it) } },
                    isError = problem != null && text.isNotBlank(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (problem == null) onConfirm(text.trim()) }),
                    shape = Corner,
                )
            }
        },
        shape = Corner,
        containerColor = Palette.Surface2,
        titleContentColor = Palette.Ink,
        textContentColor = Palette.Ink2,
    )
}
