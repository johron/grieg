package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.channels.Channel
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
    val downloadIds: Set<String> = emptySet(),
    val activeDownloads: Map<String, Float?> = emptyMap(),
    val checkingDownloads: Boolean = false,
    val artwork: Map<String, Artwork> = emptyMap(),
    val publicAlbumArt: Map<String, String> = emptyMap(),
    val pendingScrobbles: Int = 0,
    val notice: String? = null,
    val playlists: List<Playlist> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val scrobbleError: String? = null,
    val submittingScrobbles: Boolean = false,
    val mprisStatus: String = "Starting…",
    val discordStatus: String = "Disabled",
) {
    val downloadId get() = downloadIds.firstOrNull()
}

class MusicController(
    private val repository: MusicRepository,
    private val player: LocalPlayer,
    parentScope: CoroutineScope,
    val desktopIntegrationsAvailable: Boolean = false,
) {
    private val lifetime = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + lifetime)
    val downloadLocation get() = repository.downloadLocation
    private val mutableState = MutableStateFlow(MusicState())
    val state = mutableState.asStateFlow()
    private val queueLock = Mutex()
    private val pendingDownloads = ArrayDeque<Song>()
    private val downloadJobs = mutableMapOf<String, Job>()
    private val downloadCheckLock = Mutex()
    private var downloadEpoch = 0
    private var downloadChecks = 0
    private var artworkJob: Job? = null
    private var closed = false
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
            }
            update { copy(ready = true) }
            // Cached metadata is enough to browse offline. Storage reconciliation and
            // optional network work must not hold up the first library frame.
            scope.launch { attempt { reconcileDownloads() } }
            attempt {
                currentSong()?.let { song ->
                    repository.localPath(song)?.let { player.load(it, song, state.value.queue.positionMs, false) }
                }
            }
            cacheArtwork()
            flush()
        }

        scope.launch {
            state.map {
                Triple(
                    it.songs.find { song ->
                        song.id == it.queue.current?.songId
                    }?.albumId,
                    it.settings.discord.enabled,
                    it.account
                )
            }.distinctUntilChanged().collectLatest { (album, enabled, account) ->

                if (!enabled || account == null)
                    return@collectLatest

                val albumId = album.orEmpty()

                if (albumId.isBlank() ||
                    albumId in state.value.publicAlbumArt
                ) return@collectLatest

                try {
                    val url = repository.publicAlbumArt(albumId)

                    if (url != null && state.value.account == account) {
                        update {
                            copy(
                                publicAlbumArt = publicAlbumArt +
                                        (albumId to url)
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Optional artwork must not interrupt playback.
                }
            }
        }
        scope.launch {
            player.state.collect { playback ->
                update { copy(player = playback) }
            }
        }
        scope.launch {
            state.map { current ->
                val cover = current.songs.find { it.id == current.queue.current?.songId }?.coverArt
                current.queue.current?.key to current.artwork[cover]?.localUri
            }.distinctUntilChanged().collect { (_, uri) -> player.setArtwork(uri) }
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
                                Scrobble(
                                    queue.current!!.key,
                                    song.id,
                                    repository.now(),
                                    serverPending = settings.serverScrobbling,
                                    listenBrainzPending = settings.listenBrainzEnabled && settings.listenBrainzToken.isNotBlank(),
                                    title = song.title,
                                    artist = song.artist,
                                    album = song.album,
                                    duration = song.duration
                                ),
                                marked,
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
            copy(
                account = snapshot.account, songs = snapshot.songs, downloaded = snapshot.downloaded,
                queue = snapshot.queue, pendingScrobbles = snapshot.pendingScrobbles,
                playlists = snapshot.playlists, settings = snapshot.settings
            )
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
                reconcileDownloads()
            }
        }
    }

    private suspend fun reconcileDownloads() {
        val before = state.value.downloaded
        val account = state.value.account
        val ids = repository.refreshDownloads()
        if (state.value.account == account) {
            // Downloads may finish while the storage scan runs on an IO dispatcher.
            update { copy(downloaded = ids + (downloaded - before)) }
        }
    }

    fun currentSong() = state.value.songs.find { it.id == state.value.queue.current?.songId }

    private fun cacheArtwork() {
        artworkJob?.cancel()
        val snapshot = state.value
        if (snapshot.account == null) return
        val ids = (snapshot.songs.map { it.coverArt } + snapshot.playlists.map { it.coverArt })
            .filter { it.isNotBlank() }.distinct()
        artworkJob = scope.launch {
            val channel = Channel<String>(3)
            launch {
                try {
                    ids.forEach { channel.send(it) }
                } finally {
                    channel.close()
                }
            }
            repeat(3) {
                launch {
                    for (id in channel) {
                        try {
                            val art = repository.artwork(id) ?: continue
                            if (state.value.account == snapshot.account) update { copy(artwork = artwork + (id to art)) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) { /* Keep the fallback; sync retries missing covers. */
                        }
                    }
                }
            }
        }
    }

    private fun entry(song: Song) = QueueEntry("${repository.now()}-${Random.nextLong()}", song.id)

    fun connect(url: String, username: String, password: String) {
        if (closed || state.value.busy || state.value.checkingDownloads || state.value.downloadIds.isNotEmpty()) return
        update { copy(busy = true, status = "Connecting…") }
        scope.launch {
            try {
                attempt {
                    artworkJob?.cancelAndJoin()
                    queueLock.withLock {
                        repository.saveQueue(state.value.queue)
                        val snapshot = repository.connect(url, username, password)
                        player.stop()
                        previousPosition = 0
                        previousPlaying = false
                        applySnapshot(snapshot)
                        update { copy(artwork = emptyMap(), publicAlbumArt = emptyMap()) }
                        currentSong()?.let { song ->
                            repository.localPath(song)?.let { player.load(it, song, snapshot.queue.positionMs, false) }
                        }
                    }
                    update { copy(status = "Fetching library…") }
                    val songs = repository.refresh()
                    update { copy(songs = songs) }
                    syncPlaylists()
                    reconcileDownloads()
                    cacheArtwork()
                    flush()
                }
            } finally {
                update { copy(busy = false, status = null) }
            }
        }
    }

    fun refresh() {
        if (closed || state.value.busy || state.value.account == null) return
        update { copy(busy = true, status = "Syncing library…") }
        scope.launch {
            try {
                attempt {
                    val songs = repository.refresh()
                    update { copy(songs = songs) }
                    syncPlaylists()
                    reconcileDownloads()
                    cacheArtwork()
                }
                flush()
            } finally {
                update { copy(busy = false, status = null) }
            }
        }
    }

    fun download(songs: List<Song>) {
        if (closed || state.value.busy) return
        if (songs.isEmpty()) {
            update { copy(notice = "No tracks selected.") }
            return
        }
        val epoch = downloadEpoch
        val account = state.value.account
        downloadChecks++
        update { copy(checkingDownloads = true) }
        scope.launch {
            try {
                downloadCheckLock.withLock {
                    if (epoch != downloadEpoch || account != state.value.account) return@withLock
                    attempt {
                        reconcileDownloads()
                        if (epoch == downloadEpoch && account == state.value.account) queueDownloads(songs)
                    }
                }
            } finally {
                downloadChecks--
                update { copy(checkingDownloads = downloadChecks > 0) }
            }
        }
    }

    private fun queueDownloads(songs: List<Song>) {
        val pending = songs.filter {
            it.id !in state.value.downloaded &&
                    it.id !in state.value.downloadIds
        }.distinctBy { it.id }
        if (pending.isEmpty()) update { copy(notice = "Downloads checked · all selected originals are on device or queued.") }
        pendingDownloads.addAll(pending)
        update { copy(downloadIds = downloadIds + pending.map { it.id }) }
        startDownloads()
    }

    private fun startDownloads() {
        while (!closed && downloadJobs.size < 3 && pendingDownloads.isNotEmpty()) {
            val song = pendingDownloads.removeFirst()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    update { copy(activeDownloads = activeDownloads + (song.id to null)) }
                    repository.download(song) { bytes, total ->
                        update {
                            copy(
                                activeDownloads = activeDownloads +
                                        (song.id to if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null)
                            )
                        }
                    }
                    update { copy(downloaded = downloaded + song.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    update { copy(notice = "${song.title}: ${e.message ?: "Download failed"}") }
                } finally {
                    downloadJobs.remove(song.id)
                    update { copy(downloadIds = downloadIds - song.id, activeDownloads = activeDownloads - song.id) }
                    startDownloads()
                }
            }
            downloadJobs[song.id] = job
            job.start()
        }
    }

    fun cancelDownload() {
        downloadEpoch++
        pendingDownloads.clear()
        update { copy(downloadIds = downloadJobs.keys.toSet()) }
        downloadJobs.values.toList().forEach { it.cancel() }
    }

    fun removeDownload(song: Song) {
        scope.launch {
            attempt {
                queueLock.withLock {
                    if (state.value.queue.current?.songId == song.id ||
                        state.value.queue.upcoming.any { it.songId == song.id }
                    ) {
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
            update { copy(queue = PlaybackQueue(entry(song), queue.upcoming,
                history = queue.history + listOfNotNull(queue.current))) }
            loadCurrent()
        }
    }

    fun enqueue(song: Song, atBottom: Boolean = false) = editQueue {
        if (song.id in state.value.downloaded) {
            update { copy(queue = queue.enqueue(listOf(entry(song)), atBottom),
                notice = "Added to ${if (atBottom) "bottom" else "top"} of queue · ${song.title}") }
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

    fun enqueueAll(songs: List<Song>, atBottom: Boolean = false) = editQueue {
        val entries = songs.filter { it.id in state.value.downloaded }.map(::entry)
        update {
            copy(
                queue = queue.enqueue(entries, atBottom),
                notice = "Added ${entries.size} tracks to queue"
            )
        }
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
        update {
            copy(
                queue = queue.copy(
                    upcoming = humanShuffle(
                        queue.upcoming.filter { it.userAdded },
                        { artists[it.songId].orEmpty() }, artists[queue.current?.songId]
                    ) + humanShuffle(queue.upcoming.filterNot { it.userAdded },
                        { artists[it.songId].orEmpty() }, artists[queue.current?.songId])
                ),
                notice = "Queue shuffled · artists spaced out"
            )
        }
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
        val saved = playlist.trackAdditions(state.value.playlists.find { it.id == playlist.id }, repository.now())
        repository.saveLocalPlaylist(saved)
        update { copy(playlists = playlists.filterNot { it.id == saved.id } + saved, notice = "Playlist saved") }
    }

    fun deleteLocalPlaylist(playlist: Playlist) = editQueue {
        repository.deleteLocalPlaylist(playlist.id)
        update { copy(playlists = playlists.filterNot { it.id == playlist.id }) }
    }

    fun saveSettings(settings: AppSettings) {
        if (closed) return
        val normalized = settings.copy(
            volume = settings.volume.coerceIn(0f, 1f),
            listenBrainzToken = settings.listenBrainzToken.trim(),
            listenedPercent = settings.listenedPercent.coerceIn(1, 100),
            scrobbleCapSeconds = settings.scrobbleCapSeconds.coerceIn(1, 1200),
            minimumTrackSeconds = settings.minimumTrackSeconds.coerceIn(0, 300)
        )
        update { copy(settings = normalized) }
        player.setVolume(normalized.volume)
        settingsJob?.cancel()
        settingsJob =
            scope.launch { attempt { settingsLock.withLock { repository.saveSettings(state.value.settings) } } }
    }

    fun setVolume(volume: Float) {
        if (closed || !volume.isFinite()) return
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

    fun retryScrobbles() {
        scope.launch { flush() }
    }

    fun resumePlayback() {
        if (!state.value.player.playing) togglePlayback()
    }

    fun pausePlayback() {
        if (!closed) player.pause()
    }

    fun stopPlayback() = editQueue {
        player.stop()
        update { copy(queue = PlaybackQueue(upcoming = queue.upcoming)) }
        previousPlaying = false
        previousPosition = 0
    }

    fun togglePlayback() {
        if (closed) return
        if (state.value.player.playing) player.pause()
        else if (state.value.queue.current != null) player.play()
        else next()
    }

    fun seek(positionMs: Long) {
        if (closed) return
        previousPosition = positionMs
        player.seek(positionMs)
    }

    fun next() = editQueue { advance() }
    fun previous() = editQueue {
        if (state.value.queue.history.isEmpty()) {
            restart()
        } else {
            update { copy(queue = queue.previous()) }
            loadCurrent()
        }
    }
    fun restart() = seek(0)
    fun playQueueEntry(key: String) = editQueue {
        val current = state.value.queue
        val index = current.upcoming.indexOfFirst { it.key == key }
        when {
            index >= 0 -> {
                update { copy(queue = PlaybackQueue(
                    current = current.upcoming[index],
                    upcoming = current.upcoming.drop(index + 1),
                    history = current.history + listOfNotNull(current.current) + current.upcoming.take(index),
                )) }
                loadCurrent()
            }
            current.history.any { it.key == key } -> {
                update { copy(queue = queue.replayHistory(key)) }
                loadCurrent()
            }
            current.current?.key == key -> player.play()
        }
    }
    fun playFromHistory(key: String) = editQueue {
        if (state.value.queue.history.any { it.key == key }) {
            update { copy(queue = queue.replayHistory(key)) }
            loadCurrent()
        }
    }
    fun removeFromQueue(key: String) = editQueue { update { copy(queue = queue.remove(key)) } }
    fun moveInQueue(key: String, delta: Int) = editQueue { update { copy(queue = queue.move(key, delta)) } }
    fun moveInQueueTo(key: String, index: Int) = editQueue {
        update {
            val current = queue.upcoming.indexOfFirst { it.key == key }
            if (current < 0) this else copy(queue = queue.move(key, index - current))
        }
    }
    fun clearQueue() = editQueue { update { copy(queue = queue.copy(upcoming = emptyList())) } }
    fun clearQueueSection(userAdded: Boolean) = editQueue {
        update { copy(queue = queue.copy(upcoming = queue.upcoming.filterNot { it.userAdded == userAdded })) }
    }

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
            val pending = try {
                repository.pendingScrobbles()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.value.pendingScrobbles
            }
            update { copy(pendingScrobbles = pending, scrobbleError = e.message ?: "Submission failed. Will retry.") }
        } finally {
            update { copy(submittingScrobbles = false) }
            flushLock.unlock()
        }
    }

    suspend fun close() {
        if (closed) return
        closed = true
        player.pause()
        pendingDownloads.clear()
        lifetime.cancelAndJoin()
        try {
            repository.saveSettings(state.value.settings)
            repository.saveQueue(state.value.queue)
        } finally {
            player.close()
        }
    }
}
