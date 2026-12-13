package github.johron.grieg

import kotlinx.coroutines.flow.StateFlow

data class ServerAccount(
    val url: String,
    val username: String,
    val token: String,
    val salt: String,
)

data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Int,
    val suffix: String,
    val contentType: String = "",
    val size: Long = 0,
    val coverArt: String = "",
    val albumId: String = "",
    val addedAt: Long = 0,
)

data class QueueEntry(val key: String, val songId: String, val userAdded: Boolean = false)

data class PlaybackQueue(
    val current: QueueEntry? = null,
    val upcoming: List<QueueEntry> = emptyList(),
    val positionMs: Long = 0,
    val listenedMs: Long = 0,
    val scrobbled: Boolean = false,
    val history: List<QueueEntry> = emptyList(),
) {
    fun advance() = PlaybackQueue(current = upcoming.firstOrNull(), upcoming = upcoming.drop(1),
        history = history + listOfNotNull(current))
    fun previous(): PlaybackQueue = if (history.isEmpty()) this else PlaybackQueue(
        current = history.last(), upcoming = listOfNotNull(current) + upcoming, history = history.dropLast(1))
    fun prepend(entry: QueueEntry) = copy(upcoming = listOf(entry) + upcoming)
    fun append(entry: QueueEntry) = copy(upcoming = upcoming + entry)
    fun enqueue(entries: List<QueueEntry>, atBottom: Boolean = false): PlaybackQueue {
        val index = if (atBottom) upcoming.indexOfLast { it.userAdded } + 1 else 0
        return copy(upcoming = upcoming.take(index) + entries.map { it.copy(userAdded = true) } + upcoming.drop(index))
    }
    fun replayHistory(key: String): PlaybackQueue {
        val index = history.indexOfFirst { it.key == key }
        if (index < 0) return this
        return PlaybackQueue(current = history[index], history = history.take(index),
            upcoming = history.drop(index + 1) + listOfNotNull(current) + upcoming)
    }
    fun remove(key: String) = copy(upcoming = upcoming.filterNot { it.key == key })
    fun move(key: String, delta: Int): PlaybackQueue {
        val index = upcoming.indexOfFirst { it.key == key }
        if (index < 0) return this
        val target = (index + delta).coerceIn(0, upcoming.lastIndex)
        if ((minOf(index, target)..maxOf(index, target)).any { upcoming[it].userAdded != upcoming[index].userAdded }) return this
        val entries = upcoming.toMutableList()
        entries.add(target, entries.removeAt(index))
        return copy(upcoming = entries)
    }
}

data class Playlist(val id: String, val name: String, val songIds: List<String>, val local: Boolean = false,
    val coverArt: String = "", val addedAt: List<Long> = emptyList())

/** Keep timestamps attached to occurrences, including intentional duplicate tracks. */
internal fun Playlist.trackAdditions(previous: Playlist?, now: Long): Playlist {
    if (addedAt.size == songIds.size) return this
    val dates = mutableMapOf<String, ArrayDeque<Long>>()
    previous?.songIds?.forEachIndexed { index, id ->
        dates.getOrPut(id) { ArrayDeque() }.addLast(previous.addedAt.getOrElse(index) { 0 })
    }
    return copy(addedAt = songIds.map { id ->
        dates[id]?.removeFirstOrNull() ?: if (previous != null || local) now else 0
    })
}

internal expect fun formatAddedDate(timestamp: Long): String
internal fun Playlist.songAddedDate(index: Int, song: Song): Long =
    addedAt.getOrElse(index) { 0 }.takeIf { it > 0 } ?: song.addedAt

data class PlaylistCatalog(val playlists: List<Playlist>, val songs: List<Song>)

data class Artwork(val localUri: String? = null, val publicUrl: String? = null)

data class DiscordSettings(
    val enabled: Boolean = false,
    val applicationId: String = "",
    val showWhenPaused: Boolean = false,
    val hideDetails: Boolean = false,
    val showAlbum: Boolean = true,
    val showProgress: Boolean = true,
    val displayLine: String = "artist",
    val imageUrl: String = "",
    val buttonLabel: String = "",
    val buttonUrl: String = "",
)

enum class SongSort(val label: String) {
    Order("#"), Title("Title"), Artist("Artist"), Album("Album"), DateAdded("Date added"), Duration("Duration"),
}

data class AppSettings(
    val volume: Float = 1f,
    val serverScrobbling: Boolean = true,
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzToken: String = "",
    val listenedPercent: Int = 50,
    val scrobbleCapSeconds: Int = 240,
    val minimumTrackSeconds: Int = 30,
    val discord: DiscordSettings = DiscordSettings(),
    val libraryOnDevice: Boolean = true,
    val songSort: SongSort = SongSort.DateAdded,
    val songSortDescending: Boolean = true,
) {
    val scrobblingEnabled get() = serverScrobbling || (listenBrainzEnabled && listenBrainzToken.isNotBlank())
}

data class Scrobble(
    val key: String,
    val songId: String,
    val timeMs: Long,
    val serverPending: Boolean = true,
    val listenBrainzPending: Boolean = false,
    val listenBrainzRecipient: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: Int = 0,
)
data class LibrarySnapshot(
    val account: ServerAccount? = null,
    val songs: List<Song> = emptyList(),
    val downloaded: Set<String> = emptySet(),
    val queue: PlaybackQueue = PlaybackQueue(),
    val pendingScrobbles: Int = 0,
    val playlists: List<Playlist> = emptyList(),
    val settings: AppSettings = AppSettings(),
)

data class PlayerState(
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val ended: Boolean = false,
    val error: String? = null,
)

interface LocalPlayer {
    val state: StateFlow<PlayerState>
    fun load(path: String, song: Song, positionMs: Long = 0, play: Boolean = true)
    fun play()
    fun pause()
    fun seek(positionMs: Long)
    fun setVolume(volume: Float)
    fun setArtwork(uri: String?) {}
    fun stop()
    fun close()
}

interface MusicRepository {
    suspend fun artwork(coverArt: String): Artwork? = null
    suspend fun publicAlbumArt(albumId: String): String? = null
    val downloadLocation: String get() = "Application storage"
    suspend fun refreshDownloads(): Set<String> = restore().downloaded
    suspend fun restore(): LibrarySnapshot
    suspend fun connect(url: String, username: String, password: String): LibrarySnapshot
    suspend fun refresh(): List<Song>
    suspend fun refreshPlaylists(): PlaylistCatalog
    suspend fun saveLocalPlaylist(playlist: Playlist)
    suspend fun deleteLocalPlaylist(id: String)
    suspend fun saveSettings(settings: AppSettings)
    suspend fun download(song: Song, progress: (Long, Long) -> Unit)
    suspend fun deleteDownload(song: Song)
    fun localPath(song: Song): String?
    suspend fun saveQueue(queue: PlaybackQueue)
    suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue)
    suspend fun flushScrobbles(): Int
    suspend fun pendingScrobbles(): Int
    fun now(): Long
}

fun scrobbleThresholdMs(durationSeconds: Int, settings: AppSettings = AppSettings()): Long? =
    if (durationSeconds < settings.minimumTrackSeconds || durationSeconds <= 0) null
    else minOf(durationSeconds * settings.listenedPercent * 10L, settings.scrobbleCapSeconds * 1000L)

fun formatTime(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
