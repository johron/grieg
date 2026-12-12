package github.johron.grieg

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset

/** Shared by library, playlist, queue and player song surfaces. */
@Composable
internal fun SongContextMenu(
    song: Song,
    controller: MusicController,
    modifier: Modifier = Modifier,
    queueEntry: QueueEntry? = null,
    longPressMenu: Boolean = true,
    openMenuOnClick: Boolean = false,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(DpOffset.Zero) }
    val density = LocalDensity.current
    val state by controller.state.collectAsState()
    val downloaded = song.id in state.downloaded
    Box(modifier.pointerInput(density) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    val position = event.changes.first().position
                    offset = with(density) { DpOffset(position.x.toDp(), position.y.toDp()) }
                    expanded = true
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }.combinedClickable(
        onClick = if (openMenuOnClick) ({ offset = DpOffset.Zero; expanded = true }) else onClick,
        onLongClick = if (longPressMenu) ({ offset = DpOffset.Zero; expanded = true }) else null,
    )) {
        content()
        DropdownMenu(expanded, { expanded = false }, offset = offset) {
            DropdownMenuItem(text = { Text("Add to top of queue") }, enabled = downloaded, onClick = {
                controller.enqueue(song); expanded = false
            })
            DropdownMenuItem(text = { Text("Add to bottom of queue") }, enabled = downloaded, onClick = {
                controller.enqueue(song, atBottom = true); expanded = false
            })
            if (queueEntry != null && state.queue.upcoming.any { it.key == queueEntry.key }) {
                DropdownMenuItem(text = { Text("Remove from queue") }, onClick = {
                    controller.removeFromQueue(queueEntry.key); expanded = false
                })
            }
        }
    }
}
