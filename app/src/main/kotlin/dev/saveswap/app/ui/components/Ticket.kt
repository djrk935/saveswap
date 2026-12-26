package dev.saveswap.app.ui.components

import androidx.compose.animation.core.EaseOutExpo
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.TicketType
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.tabular

/** One line of the ticket: the printed [stamp] (FROM, TO), the [main] fact, and its [detail] (ids, a path). */
data class TicketField(val stamp: String, val main: String, val detail: String? = null)

/**
 * The stub, which is the backup. [serial] and [date] are the backup's time ("21:14", "Dec 25, 2026"); both are
 * null on a preview, before the backup exists, and the stub prints a blank clock there. [detail] names the backup:
 * on a ticket its folder, or once written its game key and zip, printed whole and as wide as its widest folder; a
 * [Stub] on its own keeps it to two lines ("Eden · Tears of the Kingdom").
 */
data class StubInfo(val detail: String, val serial: String? = null, val date: String? = null, val stamp: String = "BACKUP")

private val NotchRadius = 10.dp

/** A serial not printed yet: a blank clock. */
private const val BLANK_SERIAL = "--:--"

/** Details on stock: black ink, a little lighter (6.4:1 on marigold). */
private val InkSoft = Palette.StockInk.copy(alpha = 0.78f)

/**
 * The Replace ticket, the app's signature: what goes in (FROM), where (TO), and the backup stub,
 * joined at a perforation. When [torn] turns true, because the write succeeded, the stub tears off: it slides
 * 16 dp and tilts 3° about its centre, which keeps it inside the screen margin (24 dp). The system's Remove
 * animations setting makes that a cut. Nothing on the ticket is cut short: names and paths print whole, and a path
 * breaks only after a "/". With [onStubClick], the stub is a button of its own that opens the backup.
 */
@Composable
fun Ticket(fields: List<TicketField>, stub: StubInfo, torn: Boolean, modifier: Modifier = Modifier, onStubClick: (() -> Unit)? = null) {
    val tear = updateTransition(torn, label = "tear")
    val gap by tear.animateDp({ tween(520, easing = EaseOutExpo) }, label = "gap") { if (it) 16.dp else 0.dp }
    val tilt by tear.animateFloat({ tween(520, easing = EaseOutExpo) }, label = "tilt") { if (it) 3f else 0f }
    val opens = onStubClick?.let {
        // The ring hugs the stub: torn, its corner sits about 4 dp from the screen's edge, which would cut a ring 2 dp out.
        Modifier.focusRing(StubHalf, gap = 0.dp).clip(StubHalf).clickable(onClickLabel = "Open this backup", role = Role.Button, onClick = it)
    } ?: Modifier
    Row(modifier.height(IntrinsicSize.Min).semantics(mergeDescendants = true) {}) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(Palette.Marigold, TicketHalf(notchStart = false, notchEnd = true))
                .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            fields.forEach { Field(it) }
        }
        Column(
            Modifier
                // As wide as its widest line of folders, so no folder breaks.
                .width(IntrinsicSize.Max)
                .widthIn(min = 176.dp, max = 320.dp)
                .fillMaxHeight()
                .offset { IntOffset(gap.roundToPx(), 0) }
                .graphicsLayer {
                    rotationZ = tilt
                    transformOrigin = TransformOrigin.Center
                }
                // Inside the tilt, so the ring tilts with the stub.
                .then(opens)
                .background(Palette.Marigold, StubHalf)
                .drawBehind { perforation(2.dp.toPx()) }
                .padding(start = 20.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stub.stamp, style = TicketType.stamp, color = Palette.StockInk)
            Text(stub.serial ?: BLANK_SERIAL, style = TicketType.serial, color = if (stub.serial == null) InkSoft else Palette.StockInk)
            if (stub.date != null) Text(stub.date, style = MaterialTheme.typography.bodySmall.tabular(), color = Palette.StockInk)
            Column { stubLines(stub.detail).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = InkSoft) } }
        }
    }
}

@Composable
private fun Field(field: TicketField) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(field.stamp, Modifier.width(44.dp).padding(top = 4.dp), style = TicketType.stamp, color = Palette.StockInk)
        Column(Modifier.weight(1f)) {
            Text(field.main, style = MaterialTheme.typography.titleMedium, color = Palette.StockInk)
            if (field.detail != null) {
                Text(Format.breakable(Format.displayPath(field.detail)), style = MaterialTheme.typography.bodySmall.tabular(), color = InkSoft)
            }
        }
    }
}

/**
 * The stub's [detail] in lines that break only after a "/": its folders, packed into lines no longer than the longest
 * one. The stub is as wide as its widest line, so no folder breaks; a folder too long for the stub's width keeps its
 * head and tail around a "…", as [Format.displayPath] does for long ids.
 */
internal fun stubLines(detail: String): List<String> {
    val folders = FOLDER.findAll(Format.displayPath(detail)).map { f -> f.value.split('\n').joinToString("\n", transform = ::shortPiece) }.toList()
    val most = folders.maxOfOrNull { it.length } ?: 0
    return folders.fold(mutableListOf()) { lines, folder ->
        if (lines.isNotEmpty() && lines.last().length + folder.length <= most) lines[lines.lastIndex] += folder else lines += folder
        lines
    }
}

/** [piece] as it fits the stub (320 dp at its widest): whole, or its head and tail around a "…". */
private fun shortPiece(piece: String): String =
    if (piece.length <= LONGEST_PIECE) piece else piece.take(LONGEST_PIECE / 2 - 1) + "…" + piece.takeLast(LONGEST_PIECE / 2)

private const val LONGEST_PIECE = 36

/** A folder of a path with its "/", or the name it ends with. */
private val FOLDER = Regex("[^/]*/|[^/]+")

/** A backup stub on its own: the newest backup above the emulator list, or a backup in a list. */
@Composable
fun Stub(info: StubInfo, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val shape = TicketHalf(notchStart = true, notchEnd = false)
    val face: @Composable () -> Unit = {
        Row(
            Modifier.drawBehind { perforation(6.dp.toPx()) }.padding(start = 22.dp, top = 10.dp, end = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text(info.stamp, style = TicketType.stamp, color = Palette.StockInk)
                Text(info.serial ?: BLANK_SERIAL, style = TicketType.serialSmall, color = Palette.StockInk)
            }
            Column(Modifier.weight(1f, fill = false)) {
                if (info.date != null) Text(info.date, style = MaterialTheme.typography.bodySmall.tabular(), color = Palette.StockInk)
                Text(info.detail, style = MaterialTheme.typography.bodySmall, color = InkSoft, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (onClick == null) {
        Surface(modifier, shape = shape, color = Palette.Marigold, contentColor = Palette.StockInk) { face() }
    } else {
        Surface(onClick = onClick, modifier = modifier.focusRing(), shape = shape, color = Palette.Marigold, contentColor = Palette.StockInk) { face() }
    }
}

/** The perforation: a column of round holes [inset] in from the start edge, between the notches. */
private fun DrawScope.perforation(inset: Float) {
    val n = NotchRadius.toPx() + 6.dp.toPx()
    if (size.height <= n * 2) return
    val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
    drawLine(
        Palette.StockInk.copy(alpha = 0.5f),
        Offset(x, n),
        Offset(x, size.height - n),
        strokeWidth = 2.5.dp.toPx(),
        cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.01f, 6.dp.toPx())),
    )
}

/** The stub's half, notched on the perforation side. */
private val StubHalf: Shape = TicketHalf(notchStart = true, notchEnd = false)

/**
 * Half of a ticket: 12 dp corners, except a quarter-circle notch at each corner on the perforation side, so two
 * halves side by side show a round notch at both ends of the perforation (only the Replace ticket
 * and the stub have notches).
 */
private class TicketHalf(private val notchStart: Boolean, private val notchEnd: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { 12.dp.toPx() }
        val n = with(density) { NotchRadius.toPx() }
        val ltr = layoutDirection == LayoutDirection.Ltr
        val left = if (ltr) notchStart else notchEnd
        val right = if (ltr) notchEnd else notchStart
        val w = size.width
        val h = size.height
        val path = Path().apply {
            // Clockwise from the top-left corner. A notch is an arc centred on the corner, turning inward.
            if (left) {
                moveTo(0f, n)
                arcTo(Rect(-n, -n, n, n), 90f, -90f, false)
            } else {
                moveTo(0f, r)
                arcTo(Rect(0f, 0f, 2 * r, 2 * r), 180f, 90f, false)
            }
            if (right) {
                lineTo(w - n, 0f)
                arcTo(Rect(w - n, -n, w + n, n), 180f, -90f, false)
                lineTo(w, h - n)
                arcTo(Rect(w - n, h - n, w + n, h + n), 270f, -90f, false)
            } else {
                lineTo(w - r, 0f)
                arcTo(Rect(w - 2 * r, 0f, w, 2 * r), 270f, 90f, false)
                lineTo(w, h - r)
                arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 0f, 90f, false)
            }
            if (left) {
                lineTo(n, h)
                arcTo(Rect(-n, h - n, n, h + n), 0f, -90f, false)
            } else {
                lineTo(r, h)
                arcTo(Rect(0f, h - 2 * r, 2 * r, h), 90f, 90f, false)
            }
            close()
        }
        return Outline.Generic(path)
    }
}
