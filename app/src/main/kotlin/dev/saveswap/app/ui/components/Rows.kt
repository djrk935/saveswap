package dev.saveswap.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.saveswap.app.access.Status
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.TicketType
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.tabular

/** What a chip or a notice is about. Each tone is one stock colour with one job. */
enum class Tone { MARIGOLD, BLUE, GREEN, RED, NEUTRAL }

/** The tone's stock colour, always printed with [Palette.StockInk]. */
val Tone.stock: Color
    get() = when (this) {
        Tone.MARIGOLD -> Palette.Marigold
        Tone.BLUE -> Palette.Blue
        Tone.GREEN -> Palette.Green
        Tone.RED -> Palette.Red
        Tone.NEUTRAL -> Palette.Surface3
    }

/** The dark tinted block of the tone, for notices. */
val Tone.container: Color
    @Composable @ReadOnlyComposable
    get() = when (this) {
        Tone.MARIGOLD -> MaterialTheme.colorScheme.primaryContainer
        Tone.BLUE -> MaterialTheme.colorScheme.secondaryContainer
        Tone.GREEN -> MaterialTheme.colorScheme.tertiaryContainer
        Tone.RED -> MaterialTheme.colorScheme.errorContainer
        Tone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHigh
    }

/** Text on [container]: tinted from the tone, never grey on a colour. */
val Tone.onContainer: Color
    @Composable @ReadOnlyComposable
    get() = when (this) {
        Tone.MARIGOLD -> MaterialTheme.colorScheme.onPrimaryContainer
        Tone.BLUE -> MaterialTheme.colorScheme.onSecondaryContainer
        Tone.GREEN -> MaterialTheme.colorScheme.onTertiaryContainer
        Tone.RED -> MaterialTheme.colorScheme.onErrorContainer
        Tone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/**
 * One row of a list. Every list in the app uses it, so the same facts sit in the same slots everywhere (fixed
 * furniture): [leading] (a [SystemCode]), [title], [supporting], then [trailing] (chips, then
 * [Meta] columns), then a chevron when the row opens something. Lists keep it dark: no stock colour but chips.
 */
@Composable
fun ListRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    /** For a row without [onClick] that the D-pad must still reach (text below the last action), so the list scrolls to it. */
    focusable: Boolean = false,
) {
    val body: @Composable () -> Unit = {
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) Palette.Ink else Palette.Ink2,
                    // Two lines: game titles run long, and the title is what the user reads to choose.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (supporting != null) {
                    Text(supporting, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            trailing?.invoke(this)
            if (onClick != null) Icon(painterResource(Ic.chevron), contentDescription = null, tint = Palette.Ink2)
        }
    }
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.focusRing().fillMaxWidth(),
            enabled = enabled,
            shape = Corner,
            color = Palette.Surface1,
            contentColor = Palette.Ink,
        ) { body() }
    } else {
        val reach = if (focusable) modifier.focusRing().focusable() else modifier
        Surface(reach.fillMaxWidth(), shape = Corner, color = Palette.Surface1, contentColor = Palette.Ink) { body() }
    }
}

/** How a [ToggleRow] shows its state: a switch for a setting, a checkbox for a statement the user confirms. */
enum class ToggleKind { SWITCH, CHECKBOX }

/**
 * A row the user turns on or off. The whole row is one focusable and A toggles it. A setting ("Write through
 * unchecked routes") takes a switch at the end; a statement the user confirms ("Eden is closed") takes a checkbox
 * at the start.
 */
@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    kind: ToggleKind = ToggleKind.SWITCH,
) {
    Surface(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier
            .semantics { role = if (kind == ToggleKind.SWITCH) Role.Switch else Role.Checkbox }
            .focusRing()
            .fillMaxWidth(),
        enabled = enabled,
        shape = Corner,
        color = Palette.Surface1,
        contentColor = Palette.Ink,
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (kind == ToggleKind.CHECKBOX) Checkbox(checked, onCheckedChange = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Palette.Ink else Palette.Ink2)
                if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
            }
            if (kind == ToggleKind.SWITCH) {
                // The default unchecked thumb is hairline grey on a dark track, too faint to read the state.
                Switch(
                    checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    colors = SwitchDefaults.colors(uncheckedThumbColor = Palette.Ink2, uncheckedBorderColor = Palette.Ink2),
                )
            }
        }
    }
}

/**
 * A number in its own right-aligned column of tabular figures, so numbers line up down a list. The column grows with
 * the system text size.
 */
@Composable
fun Meta(text: String, modifier: Modifier = Modifier, width: Dp = 80.dp, color: Color = Palette.Ink2) {
    Text(
        text,
        modifier.width(width.scaled()),
        style = MaterialTheme.typography.bodyMedium.tabular(),
        color = color,
        textAlign = TextAlign.End,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The boxed code a row leads with ("NSW", "PS2", "GC·WII", or a Steam app ID), one width so names line up (grown
 * with the system text size, so a 7-digit ID still fits), in tabular figures so IDs line up too.
 */
@Composable
fun SystemCode(code: String, modifier: Modifier = Modifier) {
    Box(
        modifier.width(CodeWidth.scaled()).height(28.dp.scaled()).border(1.dp, Palette.Hairline, MaterialTheme.shapes.extraSmall),
        contentAlignment = Alignment.Center,
    ) {
        Text(code, style = TicketType.stamp.tabular(), color = Palette.Ink2, maxLines = 1)
    }
}

private val CodeWidth = 64.dp

/** A [SystemCode]'s room in a row without a code, so its title lines up with the rows that have one. */
@Composable
fun SystemCodeSpace() = Spacer(Modifier.width(CodeWidth.scaled()))

/**
 * This size grown with the system text size: a box whose text must still fit at the largest size. Linear on purpose:
 * from Android 14 large text grows less than the font scale, so this errs roomy, never short.
 */
@Composable
@ReadOnlyComposable
private fun Dp.scaled(): Dp = this * LocalDensity.current.fontScale

/** A state that needs nothing, kept quiet: a green dot and a word ("Ready", "On"). */
@Composable
fun ReadyMark(text: String, modifier: Modifier = Modifier) {
    Row(modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(Palette.Green, CircleShape))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.Ink2)
    }
}

/** A small chip of ticket stock: [tone]'s colour with black ink, or a dark chip for [Tone.NEUTRAL]. */
@Composable
fun StockChip(text: String, tone: Tone, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val fill = if (tone == Tone.NEUTRAL) Palette.Surface3 else tone.stock
    val ink = if (tone == Tone.NEUTRAL) Palette.Ink2 else Palette.StockInk
    Row(
        modifier.height(24.dp).background(fill, Corner).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(14.dp), tint = ink)
        Text(text, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
    }
}

/**
 * An emulator's access status. Ready stays quiet (a green dot), so stock colour in a list marks only what needs
 * a step: blue for Tap to allow and Needs Shizuku, a dark chip with a lock for Locked and Not supported.
 */
@Composable
fun StatusChip(status: Status, modifier: Modifier = Modifier) {
    when (status) {
        Status.READY -> ReadyMark(Format.status(status), modifier)
        Status.TAP_TO_ALLOW, Status.NEEDS_SHIZUKU -> StockChip(Format.status(status), Tone.BLUE, modifier, icon = Ic.key)
        Status.LOCKED, Status.NOT_SUPPORTED -> StockChip(Format.status(status), Tone.NEUTRAL, modifier, icon = Ic.lock)
    }
}

/** Marks an emulator or a screen where SaveSwap only reads and exports (design rule 8). */
@Composable
fun ReadOnlyChip(modifier: Modifier = Modifier) {
    StockChip("Read-only", Tone.NEUTRAL, modifier, icon = Ic.lock)
}
