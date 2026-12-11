package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update as updateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

data class MusicState(
    val ready: Boolean = false,
    val account: ServerAccount? = null,
    val songs: List<Song> = emptyList(),
    val downloaded: Set<String> = emptySet(),
    val queue: PlaybackQueue = PlaybackQueue(),
    val player: PlayerState = PlayerState(),
    val busy: Boolean = false,
    val status: String? = null,
    val downloadId: String? = null,
    val downloadProgress: Float? = null,
    val pendingScrobbles: Int = 0,
    val notice: String? = null,
    val playlists: List<Playlist> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val scrobbleError: String? = null,
    val submittingScrobbles: Boolean = false,
    val mprisStatus: String = "Starting…",
    val discordStatus: String = "Disabled",
)

class MusicController(
    private val repository: MusicRepository,
    private val player: LocalPlayer,
    private val scope: CoroutineScope,
    val desktopIntegrationsAvailable: Boolean = false,
) {
    val downloadLocation get() = repository.downloadLocation
    private val mutableState = MutableStateFlow(MusicState())
    val state = mutableState.asStateFlow()
    private val queueLock = Mutex()
    private var downloadJob: Job? = null
    private var previousPosition = 0L
    private var previousPlaying = false
    private var ticks = 0
    private var settingsJob: Job? = null
    private val settingsLock = Mutex()
    private val flushLock = Mutex()

    init {
        scope.launch {
            attempt {
                applySnapshot(repository.restore())
                currentSong()?.let { song ->
                    repository.localPath(song)?.let { player.load(it, song, state.value.queue.positionMs, false) }
                }
            }
            update { copy(ready = true) }
            flush()
        }
        scope.launch {
            player.state.collect { playback ->
                update { copy(player = playback) }
            }
        }
        scope.launch {
            while (isActive) {
                delay(500)
                if (!state.value.ready) continue
                queueLock.withLock {
                    val playback = player.state.value
                    val delta = playback.positionMs - previousPosition
                    if (previousPlaying && delta in 1..1500) {
                        update { copy(queue = queue.copy(listenedMs = queue.listenedMs + delta)) }
                    }
                    previousPosition = playback.positionMs
                    previousPlaying = playback.playing
                    update { copy(queue = queue.copy(positionMs = playback.positionMs)) }
                    attempt {
                        val song = currentSong()
                        val queue = state.value.queue
                        val settings = state.value.settings
                        val threshold = song?.let { scrobbleThresholdMs(it.duration, settings) }
                        if (settings.scrobblingEnabled && song != null && threshold != null && !queue.scrobbled && queue.listenedMs >= threshold) {
                            val marked = queue.copy(scrobbled = true)
                            repository.enqueueScrobble(
                                Scrobble(queue.current!!.key, song.id, repository.now(),
                                    serverPending = settings.serverScrobbling,
                                    listenBrainzPending = settings.listenBrainzEnabled && settings.listenBrainzToken.isNotBlank(),
                                    title = song.title, artist = song.artist, album = song.album, duration = song.duration), marked,
                            )
                            update { copy(queue = marked, pendingScrobbles = pendingScrobbles + 1) }
                        }
                        if (playback.ended && queue.current != null) advance()
                        if (++ticks % 10 == 0) repository.saveQueue(state.value.queue)
                    }
                }
                if (ticks % 120 == 0) flush()
            }
        }
    }

    private fun update(block: MusicState.() -> MusicState) {
        mutableState.updateFlow(block)
    }

    private fun applySnapshot(snapshot: LibrarySnapshot) {
        update {
            copy(account = snapshot.account, songs = snapshot.songs, downloaded = snapshot.downloaded,
                queue = snapshot.queue, pendingScrobbles = snapshot.pendingScrobbles,
                playlists = snapshot.playlists, settings = snapshot.settings)
        }
        player.setVolume(snapshot.settings.volume)
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update { copy(notice = e.message ?: "Something went wrong. Please try again.") }
        }
    }

    fun dismissNotice() = update { copy(notice = null) }
    fun reportIntegrations(mpris: String? = null, discord: String? = null) =
        update { copy(mprisStatus = mpris ?: mprisStatus, discordStatus = discord ?: discordStatus) }

    fun reloadDownloads() {
        scope.launch {
            attempt {
                val ids = repository.refreshDownloads()
                update { copy(downloaded = ids) }
            }
        }
    }
    fun currentSong() = state.value.songs.find { it.id == state.value.queue.current?.songId }
    private fun entry(song: Song) = QueueEntry("${repository.now()}-${Random.nextLong()}", song.id)

    fun connect(url: String, username: String, password: String) {
        if (state.value.busy || downloadJob?.isActive == true) return
        scope.launch {
            update { copy(busy = true, status = "Connecting…") }
            try {
                attempt {
                    queueLock.withLock {
                        repository.saveQueue(state.value.queue)
                        val snapshot = repository.connect(url, username, password)
                        player.stop()
                        previousPosition = 0
                        previousPlaying = false
                        applySnapshot(snapshot)
                        currentSong()?.let { song ->
                            repository.localPath(song)?.let { player.load(it, song, snapshot.queue.positionMs, false) }
                        }
                    }
                    update { copy(status = "Fetching library…") }
                    val songs = repository.refresh()
                    update { copy(songs = songs) }
                    syncPlaylists()
                    flush()
                }
            } finally {
                update { copy(busy = false, status = null) }
            }
        }
    }

    fun refresh() {
        if (state.value.busy || state.value.account == null) return
        scope.launch {
            update { copy(busy = true, status = "Syncing library…") }
            try {
                attempt {
                    val songs = repository.refresh()
                    update { copy(songs = songs) }
                    syncPlaylists()
                }
                flush()
            } finally {
                update { copy(busy = false, status = null) }
            }
        }
    }

    fun download(songs: List<Song>) {
        if (downloadJob?.isActive == true || state.value.busy) return
        val pending = songs.filter { it.isLossless && it.id !in state.value.downloaded }.distinctBy { it.id }
        if (pending.isEmpty() && songs.any { !it.isLossless && it.id !in state.value.downloaded }) {
            update { copy(notice = "Only original lossless tracks can be downloaded.") }
            return
        }
        downloadJob = scope.launch {
            try {
                for (song in pending) {
                    update { copy(downloadId = song.id, downloadProgress = null) }
                    repository.download(song) { bytes, total ->
                        mutableState.value = mutableState.value.copy(
                            downloadProgress = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null,
                        )
                    }
                    update { copy(downloaded = downloaded + song.id) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(notice = e.message ?: "Download failed. Try again.") }
            } finally {
                update { copy(downloadId = null, downloadProgress = null) }
            }
        }
    }

    fun cancelDownload() { downloadJob?.cancel() }

    fun removeDownload(song: Song) {
        scope.launch {
            attempt {
                queueLock.withLock {
                    if (state.value.queue.current?.songId == song.id ||
                        state.value.queue.upcoming.any { it.songId == song.id }) {
                        update { copy(notice = "Remove this track from playback and the queue first.") }
                        return@withLock
                    }
                    repository.deleteDownload(song)
                    update { copy(downloaded = downloaded - song.id) }
                }
            }
        }
    }

    fun play(song: Song) = editQueue {
        if (song.id !in state.value.downloaded) {
            update { copy(notice = "Download this track before playing it.") }
        } else {
            update { copy(queue = PlaybackQueue(entry(song), state.value.queue.upcoming)) }
            loadCurrent()
        }
    }

    fun enqueue(song: Song) = editQueue {
        if (song.id in state.value.downloaded) {
            update { copy(queue = queue.append(entry(song)), notice = "Added to queue · ${song.title}") }
        } else {
            update { copy(notice = "Download this track before adding it to the queue.") }
        }
    }

    fun playAll(songs: List<Song>, shuffle: Boolean = false) = editQueue {
        val local = songs.filter { it.id in state.value.downloaded }
        val ordered = if (shuffle) humanShuffle(local, Song::artist) else local
        val entries = ordered.map(::entry)
        if (entries.isNotEmpty()) {
            update { copy(queue = PlaybackQueue(entries.first(), entries.drop(1))) }
            loadCurrent()
        }
        reportSkipped(songs.size - entries.size, entries.isEmpty())
    }

    fun enqueueAll(songs: List<Song>) = editQueue {
        val entries = songs.filter { it.id in state.value.downloaded }.map(::entry)
        update { copy(queue = queue.copy(upcoming = queue.upcoming + entries),
            notice = "Added ${entries.size} tracks to queue") }
        reportSkipped(songs.size - entries.size, entries.isEmpty())
    }

    private fun reportSkipped(skipped: Int, empty: Boolean) {
        if (empty) update { copy(notice = "No downloaded tracks to play. Save this music first.") }
        else if (skipped > 0) update { copy(notice = "$skipped tracks skipped · not downloaded") }
    }

    fun playlistSongs(playlist: Playlist): List<Song> {
        val byId = state.value.songs.associateBy { it.id }
        return playlist.songIds.mapNotNull(byId::get)
    }

    fun shuffleQueue() = editQueue {
        val artists = state.value.songs.associate { it.id to it.artist }
        update { copy(queue = queue.copy(upcoming = humanShuffle(queue.upcoming,
            { artists[it.songId].orEmpty() }, artists[queue.current?.songId])),
            notice = "Queue shuffled · artists spaced out") }
    }

    private suspend fun syncPlaylists() {
        val catalog = repository.refreshPlaylists()
        update { copy(playlists = catalog.playlists, songs = catalog.songs) }
    }

    fun saveQueueAsPlaylist(name: String) {
        val ids = listOfNotNull(state.value.queue.current?.songId) + state.value.queue.upcoming.map { it.songId }
        saveLocalPlaylist(Playlist("local-${repository.now()}-${Random.nextLong()}", name.trim(), ids, true))
    }

    fun createPlaylist(name: String) =
        saveLocalPlaylist(Playlist("local-${repository.now()}-${Random.nextLong()}", name.trim(), emptyList(), true))

    fun saveLocalPlaylist(playlist: Playlist) = editQueue {
        require(playlist.local && playlist.name.isNotBlank()) { "Enter a playlist name." }
        repository.saveLocalPlaylist(playlist)
        update { copy(playlists = playlists.filterNot { it.id == playlist.id } + playlist, notice = "Playlist saved") }
    }

    fun deleteLocalPlaylist(playlist: Playlist) = editQueue {
        repository.deleteLocalPlaylist(playlist.id)
        update { copy(playlists = playlists.filterNot { it.id == playlist.id }) }
    }

    fun saveSettings(settings: AppSettings) {
        val normalized = settings.copy(volume = settings.volume.coerceIn(0f, 1f),
            listenBrainzToken = settings.listenBrainzToken.trim(), listenedPercent = settings.listenedPercent.coerceIn(1, 100),
            scrobbleCapSeconds = settings.scrobbleCapSeconds.coerceIn(1, 1200),
            minimumTrackSeconds = settings.minimumTrackSeconds.coerceIn(0, 300))
        update { copy(settings = normalized) }
        player.setVolume(normalized.volume)
        settingsJob?.cancel()
        settingsJob = scope.launch { attempt { settingsLock.withLock { repository.saveSettings(state.value.settings) } } }
    }

    fun setVolume(volume: Float) {
        val value = volume.coerceIn(0f, 1f)
        update { copy(settings = settings.copy(volume = value)) }
        player.setVolume(value)
        settingsJob?.cancel()
        settingsJob = scope.launch {
            delay(300)
            attempt { settingsLock.withLock { repository.saveSettings(state.value.settings) } }
        }
    }

    fun seekBy(deltaMs: Long) {
        val duration = state.value.player.durationMs.takeIf { it > 0 } ?: (currentSong()?.duration ?: 0) * 1000L
        seek((state.value.player.positionMs + deltaMs).coerceIn(0, duration))
    }

    fun retryScrobbles() { scope.launch { flush() } }

    fun resumePlayback() {
        if (!state.value.player.playing) togglePlayback()
    }
    fun pausePlayback() = player.pause()
    fun stopPlayback() = editQueue {
        player.stop()
        update { copy(queue = PlaybackQueue(upcoming = queue.upcoming)) }
        previousPlaying = false
        previousPosition = 0
    }
    fun togglePlayback() {
        if (state.value.player.playing) player.pause()
        else if (state.value.queue.current != null) player.play()
        else next()
    }

    fun seek(positionMs: Long) {
        previousPosition = positionMs
        player.seek(positionMs)
    }

    fun next() = editQueue { advance() }
    fun restart() = seek(0)
    fun removeFromQueue(key: String) = editQueue { update { copy(queue = queue.remove(key)) } }
    fun moveInQueue(key: String, delta: Int) = editQueue { update { copy(queue = queue.move(key, delta)) } }
    fun clearQueue() = editQueue { update { copy(queue = queue.copy(upcoming = emptyList())) } }

    private fun editQueue(block: suspend () -> Unit) {
        scope.launch {
            attempt {
                queueLock.withLock {
                    block()
                    repository.saveQueue(state.value.queue)
                }
            }
        }
    }

    private fun advance() {
        update { copy(queue = queue.advance()) }
        loadCurrent()
    }

    private fun loadCurrent() {
        previousPosition = 0
        previousPlaying = false
        val song = currentSong()
        val path = song?.let(repository::localPath)
        if (song != null && path != null) player.load(path, song)
        else {
            player.stop()
            if (song != null) update { copy(notice = "Local file is missing. Download this track again.") }
        }
    }

    private suspend fun flush() {
        if (!flushLock.tryLock()) return
        update { copy(submittingScrobbles = true) }
        // Failed submissions remain on disk; offline playback should not produce error popups.
        try {
            val pending = repository.flushScrobbles()
            update { copy(pendingScrobbles = pending, scrobbleError = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val pending = repository.pendingScrobbles()
            update { copy(pendingScrobbles = pending, scrobbleError = e.message ?: "Submission failed. Will retry.") }
        } finally {
            update { copy(submittingScrobbles = false) }
            flushLock.unlock()
        }
    }

    suspend fun close() {
        downloadJob?.cancelAndJoin()
        settingsJob?.cancelAndJoin()
        settingsLock.withLock { repository.saveSettings(state.value.settings) }
        queueLock.withLock { repository.saveQueue(state.value.queue) }
        player.close()
    }
}
