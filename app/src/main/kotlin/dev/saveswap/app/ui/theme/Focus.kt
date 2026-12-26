package dev.saveswap.app.ui.theme

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The gamepad focus ring: a 3 dp ink-white ring, 2 dp outside the element, drawn while the
 * focusable inside this modifier has focus. Put it before the clickable or focusable it marks, or on a Material
 * component's `modifier`. Touch doesn't focus clickables, so the ring only shows for the D-pad and keyboard.
 * [gap] is the space between the element and the ring; a negative gap draws the ring inside the element, for
 * elements whose container would clip it (rail items).
 */
fun Modifier.focusRing(shape: Shape = Corner, color: Color = Palette.Ink, gap: Dp = 2.dp): Modifier =
    this then FocusRingElement(shape, color, gap)

private data class FocusRingElement(val shape: Shape, val color: Color, val gap: Dp) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape, color, gap)

    override fun update(node: FocusRingNode) {
        node.shape = shape
        node.color = color
        node.gap = gap
        node.invalidateDraw()
    }
}

private val RingStroke = 3.dp

private class FocusRingNode(var shape: Shape, var color: Color, var gap: Dp) :
    Modifier.Node(), DrawModifierNode, FocusEventModifierNode, LayoutAwareModifierNode {
    private var focused = false
    private var size = IntSize.Zero

    override fun onRemeasured(size: IntSize) {
        this.size = size
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused != focused) {
            focused = focusState.isFocused
            invalidateDraw()
            if (focused) revealRing()
        }
    }

    /** Focus scrolls only to the element's own edge, which cuts the ring off at the viewport's edge: show the ring too. */
    private fun revealRing() {
        if (!isAttached) return
        val out = with(requireDensity()) { gap.toPx() + RingStroke.toPx() }
        if (out <= 0f) return
        coroutineScope.launch { bringIntoView { Rect(-out, -out, size.width + out, size.height + out) } }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        val stroke = RingStroke.toPx()
        val grow = gap.toPx() + stroke / 2
        val outline = shape.createOutline(Size(size.width + grow * 2, size.height + grow * 2), layoutDirection, this)
        translate(-grow, -grow) { drawOutline(outline, color, style = Stroke(stroke)) }
    }
}

/** When a button inside takes D-pad focus, scrolls the whole block into view, so the text above the button shows. */
fun Modifier.showWholeOnFocus(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    bringIntoViewRequester(requester).onFocusEvent { if (it.hasFocus) scope.launch { requester.bringIntoView() } }
}

/**
 * Gives this element focus when the screen appears, if the user is on the D-pad or a keyboard (not touch), so A
 * works at once. Use it on the one element each screen leads with.
 */
fun Modifier.initialFocus(): Modifier = composed {
    val requester = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(requester) {
        if (inputMode.inputMode == InputMode.Keyboard) requester.requestFocus()
    }
    focusRequester(requester)
}

/**
 * Which row of a list had the D-pad focus. A screen's model keeps one (it outlives the screen's composition), so
 * coming back with B puts focus on the row the user left from, not on the top.
 */
class FocusMemory {
    internal var key: Any? = null
}

/**
 * Marks a list row for [memory]: on the D-pad, focus returns to the row focused last, or goes to the [first] row
 * on a first visit. Put it before [focusRing] in the row's modifier.
 */
fun Modifier.focusSlot(memory: FocusMemory, key: Any, first: Boolean): Modifier = composed {
    val requester = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(requester) {
        val wanted = memory.key
        if (inputMode.inputMode == InputMode.Keyboard && (wanted == key || (wanted == null && first))) requester.requestFocus()
    }
    focusRequester(requester).onFocusChanged { if (it.isFocused) memory.key = key }
}
