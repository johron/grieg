package github.johron.grieg

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs

internal expect val isDesktopPlatform: Boolean

/** Mouse drag or touch long-press drag; ordinary touch swipes still scroll the list. */
internal fun Modifier.queueDrag(
    key: String,
    onStart: () -> Unit,
    onMove: (Float) -> Unit,
    onEnd: () -> Unit,
    onSwipe: () -> Unit,
    onSwipeOffset: (Float) -> Unit,
): Modifier = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        val start = if (down.type == PointerType.Mouse) {
            awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
        } else {
            // One recognizer owns touch arbitration. Before a long press, only a
            // strongly horizontal gesture can become a removal swipe.
            var swipe = false
            var last = down
            val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                        ?: break
                    last = change
                    if (!change.pressed) break
                    val delta = change.position - down.position
                    if (abs(delta.y) > viewConfiguration.touchSlop) break
                    if (abs(delta.x) > viewConfiguration.touchSlop * 3 && abs(delta.x) > abs(delta.y) * 3) {
                        change.consume()
                        swipe = true
                        break
                    }
                }
                true
            }
            if (swipe) {
                try {
                    while (true) {
                        val delta = last.position - down.position
                        onSwipeOffset(delta.x.coerceIn(-144.dp.toPx(), 144.dp.toPx()))
                        if (!last.pressed) {
                            if (abs(delta.x) > 72.dp.toPx() && abs(delta.x) > abs(delta.y) * 3) onSwipe()
                            break
                        }
                        last.consume()
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        last = event.changes.firstOrNull { it.id == down.id } ?: break
                    }
                } finally {
                    onSwipeOffset(0f)
                }
                null
            } else if (decided == null && last.pressed) {
                // Long press wins permanently: diagonal motion now only reorders.
                last
            } else null
        }
        if (start != null) {
            onStart()
            try {
                onMove(start.position.y - down.position.y)
                drag(start.id) { change ->
                    onMove(change.position.y - change.previousPosition.y)
                    change.consume()
                }
            } finally {
                onEnd()
            }
        }
    }
}

@Stable
internal class QueueDragState {
    var key by mutableStateOf<String?>(null)
    var center by mutableFloatStateOf(0f)
    var onPositionChanged: () -> Unit = {}

    fun moveBy(delta: Float) {
        center += delta
        onPositionChanged()
    }

    fun finish() {
        key = null
    }
}

@Composable
internal fun rememberQueueDragState(
    list: LazyListState,
    queue: PlaybackQueue,
    controller: MusicController,
): QueueDragState {
    val drag = remember { QueueDragState() }
    val latestQueue by rememberUpdatedState(queue)
    fun reorder() {
        val entries = latestQueue.upcoming
        val index = entries.indexOfFirst { it.key == drag.key }
        if (index < 0) return
        val visible = list.layoutInfo.visibleItemsInfo.filter { it.key.toString().startsWith("next-") }
        val visibleKeys = visible.map { it.key }
        // A state update may arrive before LazyColumn has remeasured the moved rows.
        // Don't interpret that stale geometry as a request to move the song back.
        if (entries.map { "next-${it.key}" }.filter { it in visibleKeys } != visibleKeys) return
        val target = visible.firstOrNull {
            drag.center >= it.offset && drag.center < it.offset + it.size
        } ?: return
        val targetIndex = entries.indexOfFirst { "next-${it.key}" == target.key }
        if (targetIndex >= 0 && targetIndex != index) controller.moveInQueueTo(entries[index].key, targetIndex)
    }
    SideEffect { drag.onPositionChanged = ::reorder }
    LaunchedEffect(drag.key) {
        if (drag.key == null) return@LaunchedEffect
        while (true) {
            val info = list.layoutInfo
            val edge = minOf(72f, (info.viewportEndOffset - info.viewportStartOffset) / 4f)
            val distance = when {
                drag.center < info.viewportStartOffset + edge -> -12f
                drag.center > info.viewportEndOffset - edge -> 12f
                else -> 0f
            }
            if (distance != 0f) list.scrollBy(distance)
            reorder()
            delay(16)
        }
    }
    return drag
}
