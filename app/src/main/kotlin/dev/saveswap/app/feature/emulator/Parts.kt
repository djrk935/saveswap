package dev.saveswap.app.feature.emulator

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Why no write may start here: [access] when All files access is off (a step the user can take), else a read-only route. */
internal data class Block(val text: String, val access: Boolean)

internal fun Engine.block(opened: Opened): Block? = writeBlock(opened)?.let { Block(it, access = !AllFilesAccess.isGranted()) }

/** A refusal shown in red at the top of a screen: what failed and the reason the engine gave. */
internal data class Refusal(val title: String, val reason: String)

/** One choice of a [Choices] group. */
internal data class Option(val value: String, val label: String)

/** A write job's "To" in names: "Eden › Player › The Legend of Zelda: TotK". */
internal fun toLabel(vararg names: String?): String = names.filterNot { it.isNullOrBlank() }.joinToString(" › ")

/** A write job's "To" in ids: "<game key> · <unit path>". */
internal fun toDetail(target: Target): String = listOfNotNull(target.gameKey, target.path.value).joinToString(" · ")

// Converters end their summaries with counts and sizes in their own format; the ticket gives them in the app's.
private val TRAILING_FACTS = Regex("""(, (\d[\d,]* (files?|blocks?|bytes)|\d+(\.\d+)? (B|KB|MB|GB)))+$""")

/** A write job's "From" detail: "Ryujinx save · 14 files · 12.6 MB". */
internal fun fromDetail(d: Detection): String =
    listOf(d.summary.replace(TRAILING_FACTS, ""), Format.count(d.fileCount, "file"), Format.size(d.totalBytes)).joinToString(" · ")

/** A game as the user sees it: their nickname, else the name SaveSwap found, else the key. */
internal fun gameTitle(nickname: String?, unit: SaveUnit): String =
    nickname?.takeIf { it.isNotBlank() } ?: unit.name?.takeIf { it.isNotBlank() } ?: unit.key

/** The Prefs id of a game's nickname: "<emulator key>/<unit key>". */
internal fun nicknameKey(emulatorKey: String, unitKey: String): String = "$emulatorKey/$unitKey"

/** The Eden profile whose folder (classic or account name) holds [path], or null. */
internal fun profileOf(profiles: List<EdenProfile>?, path: RelPath): EdenProfile? = profiles?.firstOrNull { p ->
    path.segments.any { it.equals(p.classicFolderName, ignoreCase = true) || it.equals(p.accountFolderName, ignoreCase = true) }
}

/** Deletes a staged pick no write took over. A failure only leaves a cache folder that the next start removes. */
internal suspend fun release(staged: StagedSource?) {
    if (staged == null) return
    withContext(NonCancellable + Dispatchers.IO) { runCatching { staged.close() } }
}

/** Opens the system screen for All files access; [say] gives the way there on a device without that screen. */
internal fun openAllFilesAccess(context: Context, say: (String) -> Unit) {
    try {
        context.startActivity(AllFilesAccess.requestIntent(context))
    } catch (e: ActivityNotFoundException) {
        say("Open Android Settings › Apps › SaveSwap, then turn on All files access.")
    }
}

/**
 * Why a write can't start: blue with the way to turn access on, or neutral for a route that only reads. [modifier]
 * goes on its focus stop: the Turn on button, or the read-only notice itself.
 */
@Composable
internal fun BlockNotice(block: Block, emulator: String, onTurnOn: () -> Unit, modifier: Modifier = Modifier) {
    if (block.access) {
        Notice("Turn on All files access", body = block.text, tone = Tone.BLUE, action = { SecondaryButton("Turn on", onTurnOn, modifier) })
    } else {
        // Focusable, so the D-pad can scroll back up to the reason from the actions below it.
        Notice("SaveSwap only reads $emulator for now", modifier.focusRing().focusable(), body = block.text, icon = Ic.lock)
    }
}

/** [initialFocus] when [yes]: for the one element a screen leads the D-pad with, out of several that could. */
internal fun Modifier.initialFocusIf(yes: Boolean): Modifier = if (yes) initialFocus() else this

/** The two ways in for a PC save, like PickSourceButtons, but disabled while a write block stands. [modifier] goes on the first. */
@Composable
internal fun PickButtons(onFile: () -> Unit, onFolder: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    PrimaryButton("Pick a file or zip", onFile, modifier, icon = Ic.file, enabled = enabled)
    SecondaryButton("Pick a folder", onFolder, icon = Ic.folder, enabled = enabled)
}

/**
 * One of a few choices (a profile, a region, a kind of save), each a 48 dp chip the D-pad reaches; the chosen one is
 * marigold with a check.
 */
@Composable
internal fun Choices(
    options: List<Option>,
    selected: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    lead: Modifier = Modifier,
) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, option ->
            val on = option.value == selected
            Surface(
                selected = on,
                onClick = { onSelect(option.value) },
                modifier = (if (i == 0) lead else Modifier).semantics { role = Role.RadioButton }.focusRing().heightIn(min = 48.dp),
                enabled = enabled,
                shape = Corner,
                color = if (on) Palette.Marigold else Palette.Surface2,
                contentColor = if (on) Palette.StockInk else if (enabled) Palette.Ink else Palette.Ink2,
                border = if (on) null else BorderStroke(1.dp, Palette.Hairline),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (on) Icon(painterResource(Ic.ready), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(option.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
