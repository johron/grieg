package github.johron.grieg

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollIndicatorState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal actual fun PlatformScrollbar(state: LazyListState, modifier: Modifier) {
    ScrollIndicator(state.scrollIndicatorState, state, modifier, false)
}

@Composable
internal actual fun PlatformScrollbar(state: ScrollState, modifier: Modifier, horizontal: Boolean) {
    ScrollIndicator(state.scrollIndicatorState, state, modifier, horizontal)
}

internal data class ScrollThumb(val length: Float, val offset: Float, val travel: Float, val range: Float) {
    fun scrollOffset(pointer: Float, grabOffset: Float): Float =
        if (travel > 0) ((pointer - grabOffset) / travel).coerceIn(0f, 1f) * range else 0f
}

internal fun scrollThumb(content: Int, viewport: Int, offset: Int, track: Float, minimum: Float): ScrollThumb? {
    if (content == Int.MAX_VALUE || content <= viewport || viewport <= 0 || track <= 0) return null
    val length = (track * viewport / content).coerceIn(minimum.coerceAtMost(track), track)
    val range = (content - viewport).toFloat()
    val travel = track - length
    return ScrollThumb(length, travel * (offset / range).coerceIn(0f, 1f), travel, range)
}

@Composable
private fun ScrollIndicator(
    state: ScrollIndicatorState?,
    scrollable: ScrollableState,
    modifier: Modifier,
    horizontal: Boolean,
) {
    val info = state ?: return
    if (info.contentSize <= info.viewportSize || info.contentSize == Int.MAX_VALUE || info.viewportSize <= 0) return
    val scope = rememberCoroutineScope()
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)
    // Keep the visible thumb slim, with a wider finger-sized lane along the edge.
    val touchTarget = if (horizontal) modifier.height(32.dp) else modifier.width(32.dp)
    Canvas(touchTarget.semantics {
        contentDescription = if (horizontal) "Horizontal scrollbar" else "Vertical scrollbar"
    }.pointerInput(info, scrollable, horizontal) {
        var pointer = 0f
        var grabOffset = 0f
        var dragThumb: ScrollThumb? = null
        fun moveThumb() {
            val thumb = dragThumb ?: return
            val target = thumb.scrollOffset(pointer, grabOffset)
            scope.launch {
                scrollable.scroll(MutatePriority.UserInput) {
                    scrollBy(target - info.scrollOffset)
                }
            }
        }
        detectDragGestures(
            onDragStart = { position ->
                val track = (if (horizontal) size.width else size.height).toFloat()
                val thumb = scrollThumb(info.contentSize, info.viewportSize, info.scrollOffset, track, 24.dp.toPx())
                dragThumb = thumb
                pointer = if (horizontal) position.x else position.y
                if (thumb != null) {
                    grabOffset = if (pointer in thumb.offset..(thumb.offset + thumb.length))
                        pointer - thumb.offset else thumb.length / 2
                    moveThumb()
                }
            },
            onDragEnd = { dragThumb = null },
            onDragCancel = { dragThumb = null },
        ) { change, amount ->
            change.consume()
            pointer += if (horizontal) amount.x else amount.y
            moveThumb()
        }
    }) {
        val thumb = scrollThumb(info.contentSize, info.viewportSize, info.scrollOffset,
            if (horizontal) size.width else size.height, 24.dp.toPx()) ?: return@Canvas
        val thickness = 6.dp.toPx()
        drawRoundRect(color, topLeft = if (horizontal) Offset(thumb.offset, size.height - thickness)
            else Offset(size.width - thickness, thumb.offset),
            size = if (horizontal) Size(thumb.length, thickness) else Size(thickness, thumb.length),
            cornerRadius = CornerRadius(4.dp.toPx()))
    }
}
