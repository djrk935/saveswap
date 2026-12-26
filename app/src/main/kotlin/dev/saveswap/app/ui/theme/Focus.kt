package dev.saveswap.app.ui.theme

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

private class FocusRingNode(var shape: Shape, var color: Color, var gap: Dp) : Modifier.Node(), DrawModifierNode, FocusEventModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused != focused) {
            focused = focusState.isFocused
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        val stroke = 3.dp.toPx()
        val grow = gap.toPx() + stroke / 2
        val outline = shape.createOutline(Size(size.width + grow * 2, size.height + grow * 2), layoutDirection, this)
        translate(-grow, -grow) { drawOutline(outline, color, style = Stroke(stroke)) }
    }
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
