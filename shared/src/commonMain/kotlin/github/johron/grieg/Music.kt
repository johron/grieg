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
) {
    // An m4a extension alone cannot distinguish lossless ALAC from lossy AAC.
    val isLossless: Boolean
        get() = suffix.lowercase() in setOf("flac", "wav", "aiff", "aif", "alac", "ape", "wv", "dsf", "dff") ||
            contentType.lowercase() in setOf("audio/alac", "audio/x-alac")
}

data class QueueEntry(val key: String, val songId: String)

data class PlaybackQueue(
    val current: QueueEntry? = null,
    val upcoming: List<QueueEntry> = emptyList(),
    val positionMs: Long = 0,
    val listenedMs: Long = 0,
    val scrobbled: Boolean = false,
) {
    fun advance() = PlaybackQueue(current = upcoming.firstOrNull(), upcoming = upcoming.drop(1))
    fun append(entry: QueueEntry) = copy(upcoming = upcoming + entry)
    fun remove(key: String) = copy(upcoming = upcoming.filterNot { it.key == key })
    fun move(key: String, delta: Int): PlaybackQueue {
        val index = upcoming.indexOfFirst { it.key == key }
        if (index < 0) return this
        val target = (index + delta).coerceIn(0, upcoming.lastIndex)
        val entries = upcoming.toMutableList()
        entries.add(target, entries.removeAt(index))
        return copy(upcoming = entries)
    }
}

data class Playlist(val id: String, val name: String, val songIds: List<String>, val local: Boolean = false,
    val coverArt: String = "")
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

data class AppSettings(
    val volume: Float = 1f,
    val serverScrobbling: Boolean = true,
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzToken: String = "",
    val listenedPercent: Int = 50,
    val scrobbleCapSeconds: Int = 240,
    val minimumTrackSeconds: Int = 30,
    val discord: DiscordSettings = DiscordSettings(),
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
