package github.johron.grieg

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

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
    extraItems: @Composable (() -> Unit) -> Unit = {},
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(DpOffset.Zero) }
    val density = LocalDensity.current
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
        // DropdownMenu opens below its anchor. Use a point at the pointer rather
        // than the entire row, otherwise the row height is added to the click.
        Box(Modifier.absoluteOffset(offset.x, offset.y).size(0.dp)) {
            DropdownMenu(expanded, { expanded = false }) {
                SongMenuItems(song, controller, queueEntry, { expanded = false }, extraItems)
            }
        }
    }
}

@Composable
internal fun SongMenuItems(
    song: Song,
    controller: MusicController,
    queueEntry: QueueEntry? = null,
    dismiss: () -> Unit,
    extraItems: @Composable (() -> Unit) -> Unit = {},
) {
    val state by controller.state.collectAsState()
    val downloaded = song.id in state.downloaded
    fun act(action: () -> Unit) { action(); dismiss() }
    DropdownMenuItem(text = { Text("Play") }, enabled = downloaded, onClick = {
        act { if (queueEntry != null) controller.playQueueEntry(queueEntry.key) else controller.play(song) }
    })
    DropdownMenuItem(text = { Text("Play next") }, enabled = downloaded,
        onClick = { act { controller.enqueue(song) } })
    DropdownMenuItem(text = { Text("Add to queue") }, enabled = downloaded,
        onClick = { act { controller.enqueue(song, atBottom = true) } })
    if (queueEntry != null && state.queue.upcoming.any { it.key == queueEntry.key }) {
        DropdownMenuItem(text = { Text("Remove from queue") },
            onClick = { act { controller.removeFromQueue(queueEntry.key) } })
    }
    state.playlists.filter { it.local }.forEach { playlist ->
        DropdownMenuItem(text = { Text("Add to ${playlist.name}") }, onClick = {
            act { controller.saveLocalPlaylist(playlist.copy(songIds = playlist.songIds + song.id)) }
        })
    }
    if (downloaded) {
        DropdownMenuItem(text = { Text("Remove download") }, onClick = { act { controller.removeDownload(song) } })
    } else {
        DropdownMenuItem(text = { Text("Download") }, enabled = song.id !in state.downloadIds,
            onClick = { act { controller.download(listOf(song)) } })
    }
    extraItems(dismiss)
}

@Composable
internal fun SongOptionsButton(
    song: Song,
    controller: MusicController,
    queueEntry: QueueEntry? = null,
    extraItems: @Composable (() -> Unit) -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SymbolButton("···", "Options for ${song.title}", { expanded = true })
        DropdownMenu(expanded, { expanded = false }) {
            SongMenuItems(song, controller, queueEntry, { expanded = false }, extraItems)
        }
    }
}
