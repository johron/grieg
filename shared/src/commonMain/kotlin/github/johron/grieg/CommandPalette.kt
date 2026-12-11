package github.johron.grieg

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

private data class PaletteCommand(val title: String, val hint: String = "", val run: () -> Unit)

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
        add(PaletteCommand("Play / pause", "Ctrl+Space", controller::togglePlayback))
        add(PaletteCommand("Next track", "Ctrl+Right", controller::next))
        add(PaletteCommand("Restart track", "Ctrl+Left", controller::restart))
        add(PaletteCommand("Seek forward 10 seconds", "Alt+Right") { controller.seekBy(10_000) })
        add(PaletteCommand("Seek back 10 seconds", "Alt+Left") { controller.seekBy(-10_000) })
        add(PaletteCommand("Volume up", "Ctrl+Up") { controller.setVolume(state.settings.volume + .05f) })
        add(PaletteCommand("Volume down", "Ctrl+Down") { controller.setVolume(state.settings.volume - .05f) })
        add(PaletteCommand("Shuffle upcoming queue", "Ctrl+Shift+S", controller::shuffleQueue))
        add(PaletteCommand("Shuffle downloaded library") { controller.playAll(state.songs, shuffle = true) })
        add(PaletteCommand("Clear upcoming queue", run = controller::clearQueue))
        if (state.account != null && !state.busy) add(PaletteCommand("Sync library and playlists", run = controller::refresh))
        add(PaletteCommand("Retry scrobbles", run = controller::retryScrobbles))
        add(PaletteCommand("Open library", "Ctrl+1") { onNavigate("Library") })
        add(PaletteCommand("Open playlists", "Ctrl+2") { onNavigate("Playlists") })
        add(PaletteCommand("Open queue", "Ctrl+3") { onNavigate("Queue") })
        add(PaletteCommand("Open settings", "Ctrl+,", onSettings))
        if (query.isNotBlank()) {
            state.playlists.filter { it.name.contains(query, true) }.take(20).forEach { playlist ->
                add(PaletteCommand("Play playlist · ${playlist.name}") { controller.playAll(controller.playlistSongs(playlist)) })
                add(PaletteCommand("Shuffle playlist · ${playlist.name}") { controller.playAll(controller.playlistSongs(playlist), true) })
                add(PaletteCommand("Queue playlist · ${playlist.name}") { controller.enqueueAll(controller.playlistSongs(playlist)) })
            }
            state.songs.asSequence().filter { it.id in state.downloaded &&
                "${it.title} ${it.artist} ${it.album}".contains(query, true) }.take(30).forEach { song ->
                add(PaletteCommand("Play · ${song.title}", "${song.artist} · ${song.album}") { controller.play(song) })
                add(PaletteCommand("Queue · ${song.title}", "${song.artist} · ${song.album}") { controller.enqueue(song) })
            }
        }
    }.filter { query.isBlank() || "${it.title} ${it.hint}".contains(query, true) }
    val selectedIndex = selection.coerceIn(0, (commands.size - 1).coerceAtLeast(0))
    fun runSelected(index: Int) {
        commands.getOrNull(index)?.let { onDismiss(); it.run() }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(selectedIndex, query) {
        if (commands.isNotEmpty()) listState.animateScrollToItem(selectedIndex)
    }
    Dialog(onDismissRequest = onDismiss) {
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
                LazyColumn(state = listState, modifier = Modifier.weight(1f, fill = false)) {
                    itemsIndexed(commands) { index, command ->
                        Column(Modifier.fillMaxWidth()
                            .background(if (index == selectedIndex) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
                            .semantics { selected = index == selectedIndex }
                            .clickable { runSelected(index) }.padding(12.dp)) {
                            Text(command.title, fontSize = 14.sp)
                            if (command.hint.isNotBlank()) Text(command.hint, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
