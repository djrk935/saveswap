package dev.saveswap.app.feature.apply

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus

/** [initialFocus] on the one element a screen leads with; the element changes when the screen's state moves on. */
internal fun Modifier.lead(on: Boolean): Modifier = if (on) initialFocus() else this

/**
 * The primary button while its work runs: a marigold spinner in place of the icon, on the dark stock of a button
 * that is off so it doesn't look pressable, and no action, so a second press can't start the work twice.
 */
@Composable
internal fun BusyButton(text: String, modifier: Modifier = Modifier) {
    Button(
        onClick = {},
        modifier = modifier.heightIn(min = 48.dp),
        enabled = false,
        shape = Corner,
        colors = ButtonDefaults.buttonColors(disabledContainerColor = Palette.Surface3, disabledContentColor = Palette.Ink),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Marigold, strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/**
 * A row of plain text the D-pad can reach (a file mapping, a skipped entry, a leftover). Unlike a list row's
 * title, which stops at two lines, the text wraps, because the user has to read all of it.
 */
@Composable
internal fun TextRow(text: String, modifier: Modifier = Modifier) {
    Surface(modifier.focusRing().focusable().fillMaxWidth(), shape = Corner, color = Palette.Surface1, contentColor = Palette.Ink) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
