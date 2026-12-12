package github.johron.grieg

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PlaylistsPane(state: MusicState, controller: MusicController, modifier: Modifier) {
    var selectedId by remember(state.account?.url, state.account?.username) { mutableStateOf<String?>(null) }
    var create by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    val selected = state.playlists.find { it.id == selectedId }
    if (create) PlaylistNameDialog("New local playlist", onDismiss = { create = false }) {
        controller.createPlaylist(it)
        create = false
    }
    if (rename && selected != null) PlaylistNameDialog("Rename playlist", selected.name, { rename = false }) {
        controller.saveLocalPlaylist(selected.copy(name = it))
        rename = false
    }
    Column(modifier.fillMaxHeight()) {
        if (selected == null) {
            Text("Playlists", fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Row {
                TextButton(onClick = { create = true }) { Text("New playlist") }
                TextButton(onClick = controller::refresh, enabled = !state.busy) { Text("Sync server") }
            }
            if (state.playlists.isEmpty()) {
                Text("Your server playlists appear here after syncing.\nOr create one and add tracks from the library menu.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
            }
            ScrollList(Modifier.weight(1f)) {
                items(state.playlists, key = { it.id }) { playlist ->
                    Row(Modifier.fillMaxWidth().clickable { selectedId = playlist.id }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ArtworkTile(playlistArt(playlist, state.songs), playlist.name, 56)
                        Column(Modifier.weight(1f)) {
                        Text(playlist.name, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        Text("${playlist.songIds.size} tracks · ${playlist.songIds.count { it in state.downloaded }} on device · " +
                            if (playlist.local) "Local" else "Server",
                             fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else {
            val songs = controller.playlistSongs(selected)
            TextButton(onClick = { selectedId = null }) { Text("‹ All playlists") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ArtworkTile(playlistArt(selected, state.songs), selected.name, 80)
                Column(Modifier.weight(1f)) {
                    Text(selected.name, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${selected.songIds.size} tracks · ${songs.count { it.id in state.downloaded }} on device",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            Row {
                TextButton(onClick = { controller.playAll(songs) }, enabled = songs.isNotEmpty()) { Text("Play") }
                TextButton(onClick = { controller.playAll(songs, shuffle = true) }, enabled = songs.isNotEmpty()) { Text("Shuffle") }
                var queueMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { queueMenu = true }, enabled = songs.isNotEmpty()) { Text("Queue") }
                    DropdownMenu(queueMenu, { queueMenu = false }) {
                        DropdownMenuItem(text = { Text("Add to top of queue") }, onClick = {
                            controller.enqueueAll(songs); queueMenu = false
                        })
                        DropdownMenuItem(text = { Text("Add to bottom of queue") }, onClick = {
                            controller.enqueueAll(songs, atBottom = true); queueMenu = false
                        })
                    }
                }
                TextButton(onClick = { controller.download(songs) }, enabled = !state.busy && !state.checkingDownloads &&
                    songs.any { it.id !in state.downloadIds }) { Text("Save / check") }
            }
            Text("Play replaces the queue. Queue adds to the top or bottom. Only downloaded tracks play.",
                 fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val unavailable = selected.songIds.count { id -> songs.none { it.id == id } }
            if (unavailable > 0) Text(
                "$unavailable unavailable on server",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (selected.local) {
                Row {
                    TextButton(onClick = { rename = true }) { Text("Rename") }
                    TextButton(onClick = { controller.deleteLocalPlaylist(selected); selectedId = null }) { Text("Delete") }
                }
            } else {
                Text("Managed on your server", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val byId = remember(state.songs) { state.songs.associateBy { it.id } }
            ScrollList(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(selected.songIds) { index, id ->
                    val song = byId[id]
                    if (song != null) {
                        SongRow(song, state.queue.current?.songId == id, controller = controller, onClick = {
                            if (id in state.downloaded) controller.play(song) else controller.download(listOf(song))
                        }) {
                            var queueMenu by remember { mutableStateOf(false) }
                            Box {
                                SymbolButton("+", "Queue ${song.title}", { queueMenu = true }, enabled = id in state.downloaded)
                                DropdownMenu(queueMenu, { queueMenu = false }) {
                                    DropdownMenuItem(text = { Text("Add to top of queue") }, onClick = {
                                        controller.enqueue(song); queueMenu = false
                                    })
                                    DropdownMenuItem(text = { Text("Add to bottom of queue") }, onClick = {
                                        controller.enqueue(song, atBottom = true); queueMenu = false
                                    })
                                }
                            }
                        }
                    } else Text("Unavailable track", modifier = Modifier.padding(12.dp))
                    if (selected.local) {
                        fun move(delta: Int) {
                            val ids = selected.songIds.toMutableList()
                            val target = (index + delta).coerceIn(0, ids.lastIndex)
                            ids.add(target, ids.removeAt(index))
                            controller.saveLocalPlaylist(selected.copy(songIds = ids))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            SymbolButton("↑", "Move track up", { move(-1) }, enabled = index > 0)
                            SymbolButton("↓", "Move track down", { move(1) }, enabled = index < selected.songIds.lastIndex)
                            SymbolButton("×", "Remove track from playlist", {
                                controller.saveLocalPlaylist(selected.copy(songIds = selected.songIds.filterIndexed { i, _ -> i != index }))
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaylistNameDialog(title: String, initial: String = "", onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
        confirmButton = { Button(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
