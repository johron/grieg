package github.johron.grieg

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MusicControllerTest {
    @Test
    fun cachedLibraryIsReadyWhileDownloadVerificationIsStillRunning() = runTest {
        val repository = FakeRepository()
        val scan = CompletableDeferred<Unit>()
        repository.scanAction = { scan.await() }
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        assertFalse(controller.state.value.ready)
        runCurrent()
        assertTrue(controller.state.value.ready)
        assertEquals(listOf(repository.song), controller.state.value.songs)
        assertEquals(setOf(repository.song.id), controller.state.value.downloaded)
        repository.files.clear()
        scan.complete(Unit)
        runCurrent()
        assertTrue(controller.state.value.downloaded.isEmpty())
    }

    @Test
    fun cancelDuringStorageCheckDoesNotStartDownloadsLater() = runTest {
        val repository = FakeRepository()
        val gate = CompletableDeferred<Unit>()
        repository.scanAction = { gate.await() }
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        var downloads = 0
        repository.downloadAction = { downloads++ }
        controller.download(listOf(repository.song.copy(id = "new")))
        runCurrent()
        assertTrue(controller.state.value.checkingDownloads)
        controller.cancelDownload()
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, downloads)
        assertFalse(controller.state.value.checkingDownloads)
        assertTrue(controller.state.value.downloadIds.isEmpty())
    }

    @Test
    fun saveAllRepairsDeletedFilesAndDownloadsEveryOriginalFormat() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        assertTrue(repository.song.id in controller.state.value.downloaded)
        repository.files.clear() // Deleted outside Grieg; UI state is now stale.
        var downloads = 0
        repository.downloadAction = { downloads++ }
        val lossy = repository.song.copy(id = "mp3", suffix = "mp3")
        val ambiguous = repository.song.copy(id = "m4a", suffix = "m4a")
        controller.download(listOf(repository.song, lossy, ambiguous))
        runCurrent()
        assertEquals(3, downloads)
        assertEquals(setOf(repository.song.id, lossy.id, ambiguous.id), controller.state.value.downloaded)
        controller.download(listOf(repository.song, lossy, ambiguous))
        runCurrent()
        assertEquals(3, downloads)
        assertTrue(controller.state.value.notice.orEmpty().contains("Downloads checked"))
    }

    @Test
    fun downloadsAreBoundedDeduplicatedAndFailuresDoNotStopTheQueue() = runTest {
        val repository = FakeRepository()
        var active = 0
        var peak = 0
        val started = mutableListOf<String>()
        repository.downloadAction = { song ->
            started += song.id
            active++
            peak = maxOf(peak, active)
            try {
                delay(1000)
                if (song.id == "2") error("Network failure")
            } finally { active-- }
        }
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        val songs = (1..6).map { repository.song.copy(id = "$it") }
        controller.download(songs.take(4))
        controller.download(songs) // Append during an active batch; existing IDs are ignored.
        runCurrent()
        assertEquals(3, active)
        assertEquals(6, controller.state.value.downloadIds.size)
        advanceTimeBy(2500)
        runCurrent()
        assertEquals(3, peak)
        assertEquals(6, started.distinct().size)
        assertEquals(6, started.size)
        assertTrue(controller.state.value.downloadIds.isEmpty())
        assertTrue(controller.state.value.downloaded.containsAll(listOf("1", "3", "4", "5", "6")))
        assertFalse("2" in controller.state.value.downloaded)
    }

    @Test
    fun cancellationClearsWaitingTracksAndShutdownIsIdempotent() = runTest {
        val repository = FakeRepository()
        val gate = CompletableDeferred<Unit>()
        var started = 0
        repository.downloadAction = { started++; gate.await() }
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        val songs = (1..8).map { repository.song.copy(id = "$it") }
        controller.download(songs)
        runCurrent()
        controller.cancelDownload()
        runCurrent()
        assertEquals(3, started)
        assertTrue(controller.state.value.downloadIds.isEmpty())
        controller.download(songs.take(1))
        runCurrent()
        assertEquals(4, started)
        controller.close()
        controller.close()
        val saved = repository.queueSaves
        gate.complete(Unit)
        advanceTimeBy(6000)
        runCurrent()
        assertEquals(1, player.closes)
        assertEquals(saved, repository.queueSaves)
        assertFalse("1" in controller.state.value.downloaded)
        controller.download(songs)
        runCurrent()
        assertEquals(4, started)
    }

    @Test
    fun seekingDoesNotScrobbleButListeningDoesAndOnlyOnce() = runTest {
        val repository = FakeRepository()
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        controller.play(repository.song)
        runCurrent()
        controller.seek(25_000)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(repository.scrobbles.isEmpty())
        controller.seek(0)
        for (second in 1..22) {
            player.state.value = PlayerState(playing = true, positionMs = second * 1000L, durationMs = 30_000)
            advanceTimeBy(1000)
            runCurrent()
        }
        assertEquals(1, repository.scrobbles.size)
        assertTrue(controller.state.value.queue.scrobbled)
    }

    @Test
    fun onlyLocalTracksCanPlayAndCompletionAdvancesQueue() = runTest {
        val repository = FakeRepository()
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        controller.play(repository.song.copy(id = "not-downloaded"))
        runCurrent()
        assertNull(player.loadedPath)
        controller.play(repository.song)
        controller.enqueue(repository.song)
        runCurrent()
        val firstKey = controller.state.value.queue.current!!.key
        player.state.value = PlayerState(ended = true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("/local/file.flac", player.loadedPath)
        assertNotEquals(firstKey, controller.state.value.queue.current!!.key)
        assertTrue(controller.state.value.queue.upcoming.isEmpty())
        player.state.value = PlayerState(ended = true)
        advanceTimeBy(500)
        runCurrent()
        assertNull(controller.state.value.queue.current)
        assertFalse(player.state.value.playing)
    }

    @Test
    fun playlistPlayReplacesQueueAppendPreservesDuplicatesAndShuffleKeepsCurrent() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        controller.enqueue(repository.song)
        runCurrent()
        controller.playAll(listOf(repository.song, repository.song, repository.song.copy(id = "remote")))
        runCurrent()
        val current = controller.state.value.queue.current
        assertEquals(1, controller.state.value.queue.upcoming.size)
        controller.enqueueAll(listOf(repository.song, repository.song))
        runCurrent()
        val keys = controller.state.value.queue.upcoming.map { it.key }.toSet()
        assertEquals(3, keys.size)
        controller.shuffleQueue()
        runCurrent()
        assertEquals(current, controller.state.value.queue.current)
        assertEquals(keys, controller.state.value.queue.upcoming.map { it.key }.toSet())
        controller.saveQueueAsPlaylist("My mix")
        runCurrent()
        assertEquals(List(4) { repository.song.id }, repository.playlists.single().songIds)
    }

    @Test
    fun disabledScrobblingAndVolumeSettingsAreRespected() = runTest {
        val repository = FakeRepository()
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        controller.saveSettings(AppSettings(serverScrobbling = false, volume = .4f))
        controller.play(repository.song)
        runCurrent()
        for (second in 1..25) {
            player.state.value = PlayerState(playing = true, positionMs = second * 1000L)
            advanceTimeBy(1000)
            runCurrent()
        }
        assertTrue(repository.scrobbles.isEmpty())
        assertEquals(.4f, player.appliedVolume)
        controller.setVolume(2f)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1f, repository.preferences.volume)
        controller.saveSettings(AppSettings(serverScrobbling = false, listenBrainzEnabled = true, listenBrainzToken = "token"))
        advanceTimeBy(500)
        runCurrent()
        val listen = repository.scrobbles.single()
        assertFalse(listen.serverPending)
        assertTrue(listen.listenBrainzPending)
        assertEquals(repository.song.title, listen.title)
    }

    @Test
    fun repeatedDragTargetsDoNotMoveAnEntryPastTheRequestedPosition() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        controller.enqueueAll(List(5) { repository.song })
        runCurrent()
        val original = controller.state.value.queue.upcoming
        repeat(4) { controller.moveInQueueTo(original.first().key, 2) }
        runCurrent()
        assertEquals(listOf(original[1], original[2], original[0], original[3], original[4]),
            controller.state.value.queue.upcoming)
    }

    @Test
    fun queueInsertionDefaultsToTopAndBulkInsertionKeepsOrder() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        controller.enqueue(repository.song)
        runCurrent()
        val original = controller.state.value.queue.upcoming.single()
        controller.enqueue(repository.song)
        runCurrent()
        val top = controller.state.value.queue.upcoming.first()
        assertEquals(original, controller.state.value.queue.upcoming.last())
        controller.enqueue(repository.song, atBottom = true)
        runCurrent()
        val bottom = controller.state.value.queue.upcoming.last()
        assertEquals(listOf(top, original, bottom), controller.state.value.queue.upcoming)
        controller.enqueueAll(listOf(repository.song, repository.song))
        runCurrent()
        assertEquals(listOf(top, original, bottom), controller.state.value.queue.upcoming.drop(2))
        controller.enqueueAll(listOf(repository.song), atBottom = true)
        runCurrent()
        assertEquals(bottom, controller.state.value.queue.upcoming[4])
    }

    @Test
    fun userQueueIsSeparateFromPlaylistAndClearsIndependently() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        controller.playAll(List(3) { repository.song })
        runCurrent()
        val context = controller.state.value.queue.upcoming
        assertTrue(context.none { it.userAdded })
        controller.enqueue(repository.song, atBottom = true)
        controller.enqueueAll(List(2) { repository.song }, atBottom = true)
        runCurrent()
        val added = controller.state.value.queue.upcoming.take(3)
        assertTrue(added.all { it.userAdded })
        assertEquals(context, controller.state.value.queue.upcoming.drop(3))
        controller.shuffleQueue()
        runCurrent()
        assertEquals(added.toSet(), controller.state.value.queue.upcoming.take(3).toSet())
        assertEquals(context.toSet(), controller.state.value.queue.upcoming.drop(3).toSet())
        controller.clearQueueSection(userAdded = true)
        runCurrent()
        assertEquals(context.toSet(), controller.state.value.queue.upcoming.toSet())
        controller.enqueue(repository.song)
        runCurrent()
        controller.clearQueueSection(userAdded = false)
        runCurrent()
        assertEquals(1, controller.state.value.queue.upcoming.size)
        assertTrue(controller.state.value.queue.upcoming.single().userAdded)
    }

    @Test
    fun queueSelectionSkipsToExactOccurrenceAndPreservesHistory() = runTest {
        val repository = FakeRepository()
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        controller.playAll(List(4) { repository.song })
        runCurrent()
        val original = controller.state.value.queue
        val target = original.upcoming[1]
        controller.playQueueEntry(target.key)
        runCurrent()
        val selected = controller.state.value.queue
        assertEquals(target, selected.current)
        assertEquals(original.upcoming.drop(2), selected.upcoming)
        assertEquals(listOf(original.current, original.upcoming[0]), selected.history)
        assertTrue(player.state.value.playing)
        controller.playQueueEntry(original.current!!.key)
        runCurrent()
        assertEquals(original, controller.state.value.queue)
        controller.playQueueEntry("missing")
        runCurrent()
        assertEquals(original, controller.state.value.queue)
        player.pause()
        controller.playQueueEntry(original.current.key)
        runCurrent()
        assertEquals(original, controller.state.value.queue)
        assertTrue(player.state.value.playing)
    }

    @Test
    fun historySelectionReplaysWithoutDiscardingTheForwardQueue() = runTest {
        val repository = FakeRepository()
        val controller = MusicController(repository, FakePlayer(), backgroundScope)
        runCurrent()
        controller.playAll(List(3) { repository.song })
        runCurrent()
        val original = controller.state.value.queue
        controller.next()
        controller.next()
        runCurrent()
        controller.playFromHistory(original.current!!.key)
        runCurrent()
        assertEquals(original, controller.state.value.queue)
    }

    @Test
    fun previousLoadsPriorEntryAndNextReturnsToCurrentEvenAfterQueueEnds() = runTest {
        val repository = FakeRepository()
        val player = FakePlayer()
        val controller = MusicController(repository, player, backgroundScope)
        runCurrent()
        controller.playAll(listOf(repository.song, repository.song))
        runCurrent()
        val first = controller.state.value.queue.current
        val second = controller.state.value.queue.upcoming.single()
        controller.next()
        runCurrent()
        controller.previous()
        runCurrent()
        assertEquals(first, controller.state.value.queue.current)
        assertEquals(listOf(second), controller.state.value.queue.upcoming)
        assertTrue(player.state.value.playing)
        controller.previous()
        runCurrent()
        assertEquals(first, controller.state.value.queue.current)
        controller.next()
        controller.next()
        runCurrent()
        assertNull(controller.state.value.queue.current)
        controller.previous()
        runCurrent()
        assertEquals(second, controller.state.value.queue.current)
        assertTrue(player.state.value.playing)
    }

    private class FakePlayer : LocalPlayer {
        override val state = MutableStateFlow(PlayerState())
        var loadedPath: String? = null
        var appliedVolume = 1f
        var closes = 0
        override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
            loadedPath = path
            state.value = PlayerState(playing = play, positionMs = positionMs, durationMs = song.duration * 1000L)
        }
        override fun play() { state.value = state.value.copy(playing = true) }
        override fun pause() { state.value = state.value.copy(playing = false) }
        override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { appliedVolume = volume }
        override fun stop() { state.value = PlayerState() }
        override fun close() { closes++ }
    }

    private class FakeRepository : MusicRepository {
        val song = Song("one", "One", "Artist", "Album", 30, "flac")
        val scrobbles = mutableListOf<Scrobble>()
        var playlists = emptyList<Playlist>()
        var preferences = AppSettings()
        var queueSaves = 0
        var downloadAction: suspend (Song) -> Unit = {}
        val files = mutableSetOf(song.id)
        var scanAction: suspend () -> Unit = {}
        override suspend fun refreshDownloads(): Set<String> {
            scanAction()
            return files.toSet()
        }
        override suspend fun restore() = LibrarySnapshot(songs = listOf(song), downloaded = setOf(song.id))
        override suspend fun connect(url: String, username: String, password: String) = restore()
        override suspend fun refresh() = listOf(song)
        override suspend fun refreshPlaylists() = PlaylistCatalog(playlists, listOf(song))
        override suspend fun saveLocalPlaylist(playlist: Playlist) { playlists = playlists.filterNot { it.id == playlist.id } + playlist }
        override suspend fun deleteLocalPlaylist(id: String) { playlists = playlists.filterNot { it.id == id } }
        override suspend fun saveSettings(settings: AppSettings) { preferences = settings }
        override suspend fun download(song: Song, progress: (Long, Long) -> Unit) {
            downloadAction(song)
            files += song.id
        }
        override suspend fun deleteDownload(song: Song) { files -= song.id }
        override fun localPath(song: Song) = if (song.id in files) "/local/file.flac" else null
        override suspend fun saveQueue(queue: PlaybackQueue) { queueSaves++ }
        override suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue) { scrobbles += scrobble }
        override suspend fun flushScrobbles() = 0
        override suspend fun pendingScrobbles() = scrobbles.size
        override fun now() = 1_700_000_000_000
    }
}
