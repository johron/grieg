package github.johron.grieg

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun sortedSongs(songs: List<Song>, sort: SongSort, descending: Boolean,
    addedDates: List<Long> = songs.map { it.addedAt }): List<IndexedValue<Song>> {
    val entries = songs.withIndex().toList()
    if (sort == SongSort.DateAdded) {
        // Unknown historical dates always stay last, in their original order.
        return entries.sortedWith(compareBy<IndexedValue<Song>> { addedDates.getOrElse(it.index) { 0 } <= 0 }
            .thenComparator { a, b ->
                val first = addedDates.getOrElse(a.index) { 0 }
                val second = addedDates.getOrElse(b.index) { 0 }
                if (descending) second.compareTo(first) else first.compareTo(second)
            })
    }
    val sorted = when (sort) {
        SongSort.Order -> entries
        SongSort.Title -> entries.sortedBy { it.value.title.lowercase() }
        SongSort.Artist -> entries.sortedBy { it.value.artist.lowercase() }
        SongSort.Album -> entries.sortedBy { it.value.album.lowercase() }
        SongSort.Duration -> entries.sortedBy { it.value.duration }
        SongSort.DateAdded -> entries
    }
    return if (descending) sorted.reversed() else sorted
}

@Composable
internal fun SongTable(
    songs: List<Song>,
    state: MusicState,
    controller: MusicController,
    modifier: Modifier = Modifier,
    addedDates: List<Long> = songs.map { it.addedAt },
    resetKey: Any? = null,
    menuItems: @Composable (Int, Song, () -> Unit) -> Unit = { _, _, _ -> },
    action: @Composable (Int, Song) -> Unit,
) {
    val sort = state.settings.songSort
    val descending = state.settings.songSortDescending
    val entries = remember(songs, sort, descending, addedDates) { sortedSongs(songs, sort, descending, addedDates) }
    // Do not restore an old offset or retain an anchor from the previous ordering.
    val listState = remember { LazyListState() }
    LaunchedEffect(entries, resetKey, sort, descending) { listState.scrollToItem(0) }
    fun select(column: SongSort) {
        controller.saveSettings(state.settings.copy(
            songSort = column,
            songSortDescending = if (sort == column) !descending else column == SongSort.DateAdded,
        ))
    }
    BoxWithConstraints(modifier) {
        val expanded = maxWidth >= 680.dp
        val albumVisible = maxWidth >= 480.dp
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        @Composable
        fun Header(column: SongSort, modifier: Modifier) {
            Text(column.label + if (sort == column) (if (descending) " ↓" else " ↑") else "",
                modifier.clickable { select(column) }.padding(vertical = 12.dp)
                    .semantics { contentDescription = "Sort by ${column.label}, " +
                        if (sort == column) (if (descending) "descending" else "ascending") else "not sorted" },
                color = if (sort == column) MaterialTheme.colorScheme.primary else muted,
                fontSize = 12.sp, maxLines = 1)
        }
        Column {
            if (expanded) {
                Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Header(SongSort.Order, Modifier.width(36.dp))
                    Header(SongSort.Title, Modifier.weight(1.5f))
                    Header(SongSort.Artist, Modifier.weight(1f))
                    Header(SongSort.Album, Modifier.weight(1f))
                    Header(SongSort.DateAdded, Modifier.width(100.dp))
                    Header(SongSort.Duration, Modifier.width(76.dp))
                    Spacer(Modifier.width(48.dp))
                }
            } else {
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${songs.size} tracks", Modifier.weight(1f), color = muted, fontSize = 12.sp)
                    Box {
                        TextButton(onClick = { menu = true }) {
                            Text("Sort: ${if (sort == SongSort.Order) "Original order" else sort.label} ${if (descending) "↓" else "↑"}")
                        }
                        DropdownMenu(menu, { menu = false }) {
                            SongSort.entries.forEach { column ->
                                DropdownMenuItem(text = { Text(if (column == SongSort.Order) "Original order" else column.label) },
                                    onClick = { select(column); menu = false })
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .5f))
            ScrollList(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(entries, key = { _, entry -> "${entry.index}-${entry.value.id}" }) { displayIndex, entry ->
                    val song = entry.value
                    val downloaded = song.id in state.downloaded
                    val active = state.queue.current?.songId == song.id
                    SwipeAction(downloaded && !isDesktopPlatform, "＋  Add to queue",
                        onSwipe = { controller.enqueue(song, atBottom = true) }) {
                        SongContextMenu(song, controller, onClick = {
                            if (downloaded) controller.play(song) else controller.download(listOf(song))
                        }, extraItems = { dismiss -> menuItems(entry.index, song, dismiss) }) {
                            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                                .padding(vertical = 7.dp, horizontal = 0.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (expanded) Text("${displayIndex + 1}", Modifier.width(36.dp), color = muted, fontSize = 12.sp)
                                Row(Modifier.weight(1.5f), verticalAlignment = Alignment.CenterVertically) {
                                    TrackTile(song, 40)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(song.title, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(if (expanded) (if (downloaded) "↓ · " else "") + song.suffix.uppercase()
                                            else if (sort == SongSort.DateAdded)
                                                "${song.artist} · ${formatAddedDate(addedDates.getOrElse(entry.index) { 0 })}"
                                            else song.artist + if (!albumVisible) " · ${song.album}" else "",
                                            color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (expanded) Text(song.artist, Modifier.weight(1f).padding(end = 12.dp),
                                    color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (albumVisible) Text(song.album, Modifier.weight(1f).padding(end = 12.dp),
                                    color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (expanded) Text(formatAddedDate(addedDates.getOrElse(entry.index) { 0 }),
                                    Modifier.width(100.dp), color = muted, fontSize = 11.sp, maxLines = 1)
                                Text(formatTime(song.duration * 1000L), Modifier.width(if (expanded) 76.dp else 40.dp),
                                    color = muted, fontSize = 12.sp)
                                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { action(entry.index, song) }
                            }
                        }
                    }
                }
            }
        }
    }
}
