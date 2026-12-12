package github.johron.grieg

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

private data class PaletteCommand(val title: String, val hint: String = "", val coverArt: String? = null,
    val song: Song? = null, val run: () -> Unit)

@Composable
internal fun CommandPalette(
    state: MusicState,
    controller: MusicController,
    onDismiss: () -> Unit,
    onNavigate: (String) -> Unit,
    onSettings: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selection by remember(query) { mutableStateOf(0) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val commands = buildList {
        add(PaletteCommand("Play / pause", "Ctrl+Space", run = controller::togglePlayback))
        add(PaletteCommand("Next track", "Ctrl+Right", run = controller::next))
        add(PaletteCommand("Previous track", "Ctrl+Left", run = controller::previous))
        add(PaletteCommand("Restart track", run = controller::restart))
        add(PaletteCommand("Seek forward 10 seconds", "Alt+Right") { controller.seekBy(10_000) })
        add(PaletteCommand("Seek back 10 seconds", "Alt+Left") { controller.seekBy(-10_000) })
        add(PaletteCommand("Volume up", "Ctrl+Up") { controller.setVolume(state.settings.volume + .05f) })
        add(PaletteCommand("Volume down", "Ctrl+Down") { controller.setVolume(state.settings.volume - .05f) })
        add(PaletteCommand("Shuffle upcoming queue", "Ctrl+Shift+S", run = controller::shuffleQueue))
        add(PaletteCommand("Shuffle downloaded library") { controller.playAll(state.songs, shuffle = true) })
        add(PaletteCommand("Clear upcoming queue", run = controller::clearQueue))
        if (state.account != null && !state.busy) add(PaletteCommand("Sync library and playlists", run = controller::refresh))
        add(PaletteCommand("Retry scrobbles", run = controller::retryScrobbles))
        add(PaletteCommand("Open library", "Ctrl+1") { onNavigate("Library") })
        add(PaletteCommand("Open playlists", "Ctrl+2") { onNavigate("Playlists") })
        add(PaletteCommand("Open queue", "Ctrl+3") { onNavigate("Queue") })
        add(PaletteCommand("Open settings", "Ctrl+,", run = onSettings))
        if (query.isNotBlank()) {
            state.playlists.filter { it.name.contains(query, true) }.take(20).forEach { playlist ->
                val art = playlistArt(playlist, state.songs)
                add(PaletteCommand("Play playlist · ${playlist.name}", coverArt = art) { controller.playAll(controller.playlistSongs(playlist)) })
                add(PaletteCommand("Shuffle playlist · ${playlist.name}", coverArt = art) { controller.playAll(controller.playlistSongs(playlist), true) })
                add(PaletteCommand("Queue playlist · ${playlist.name}", coverArt = art) { controller.enqueueAll(controller.playlistSongs(playlist)) })
                add(PaletteCommand("Queue playlist at bottom · ${playlist.name}", coverArt = art) { controller.enqueueAll(controller.playlistSongs(playlist), atBottom = true) })
            }
            state.songs.asSequence().filter { it.id in state.downloaded &&
                "${it.title} ${it.artist} ${it.album}".contains(query, true) }.take(30).forEach { song ->
                add(PaletteCommand("Play · ${song.title}", "${song.artist} · ${song.album}", song.coverArt, song) { controller.play(song) })
                add(PaletteCommand("Queue · ${song.title}", "${song.artist} · ${song.album}", song.coverArt, song) { controller.enqueue(song) })
                add(PaletteCommand("Queue at bottom · ${song.title}", "${song.artist} · ${song.album}", song.coverArt, song) { controller.enqueue(song, atBottom = true) })
            }
        }
    }.filter { query.isBlank() || "${it.title} ${it.hint}".contains(query, true) }
    val selectedIndex = selection.coerceIn(0, (commands.size - 1).coerceAtLeast(0))
    fun runSelected(index: Int) {
        commands.getOrNull(index)?.let { onDismiss(); it.run() }
    }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
        }
        LaunchedEffect(selectedIndex, query) {
            if (commands.isNotEmpty()) listState.animateScrollToItem(selectedIndex)
        }
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
            .heightIn(max = 640.dp).onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                    Key.DirectionDown -> { selection = (selectedIndex + 1).coerceAtMost((commands.size - 1).coerceAtLeast(0)); true }
                    Key.DirectionUp -> { selection = (selectedIndex - 1).coerceAtLeast(0); true }
                    Key.Enter, Key.NumPadEnter -> { runSelected(selectedIndex); true }
                    Key.Escape -> { onDismiss(); true }
                    Key.K -> if (it.isCtrlPressed) { onDismiss(); true } else false
                    else -> false
                }
            }) {
            Column(Modifier.padding(16.dp)) {
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Commands, tracks, playlists…") },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus))
                Text("↑↓ select · Enter run · Esc close", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                if (commands.isEmpty()) Text("No matching commands or downloaded tracks.", Modifier.padding(12.dp))
                ScrollList(state = listState, modifier = Modifier.weight(1f, fill = false)) {
                    itemsIndexed(commands) { index, command ->
                        val row: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth()
                            .background(if (index == selectedIndex) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
                            .semantics { selected = index == selectedIndex }
                            .then(if (command.song == null) Modifier.clickable { runSelected(index) } else Modifier).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            command.coverArt?.let { ArtworkTile(it, command.title.substringAfter(" · "), 40) }
                            Column(Modifier.weight(1f)) {
                            Text(command.title, fontSize = 14.sp)
                            if (command.hint.isNotBlank()) Text(command.hint, fontSize = 11.sp,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        }
                        if (command.song != null) SongContextMenu(command.song, controller,
                            onClick = { runSelected(index) }, content = row)
                        else row()
                    }
                }
            }
        }
    }
}
