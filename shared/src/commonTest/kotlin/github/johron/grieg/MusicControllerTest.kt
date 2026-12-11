package github.johron.grieg

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MusicControllerTest {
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

    private class FakePlayer : LocalPlayer {
        override val state = MutableStateFlow(PlayerState())
        var loadedPath: String? = null
        var appliedVolume = 1f
        override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
            loadedPath = path
            state.value = PlayerState(playing = play, positionMs = positionMs, durationMs = song.duration * 1000L)
        }
        override fun play() { state.value = state.value.copy(playing = true) }
        override fun pause() { state.value = state.value.copy(playing = false) }
        override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) { appliedVolume = volume }
        override fun stop() { state.value = PlayerState() }
        override fun close() = Unit
    }

    private class FakeRepository : MusicRepository {
        val song = Song("one", "One", "Artist", "Album", 30, "flac")
        val scrobbles = mutableListOf<Scrobble>()
        var playlists = emptyList<Playlist>()
        var preferences = AppSettings()
        override suspend fun restore() = LibrarySnapshot(songs = listOf(song), downloaded = setOf(song.id))
        override suspend fun connect(url: String, username: String, password: String) = restore()
        override suspend fun refresh() = listOf(song)
        override suspend fun refreshPlaylists() = PlaylistCatalog(playlists, listOf(song))
        override suspend fun saveLocalPlaylist(playlist: Playlist) { playlists = playlists.filterNot { it.id == playlist.id } + playlist }
        override suspend fun deleteLocalPlaylist(id: String) { playlists = playlists.filterNot { it.id == id } }
        override suspend fun saveSettings(settings: AppSettings) { preferences = settings }
        override suspend fun download(song: Song, progress: (Long, Long) -> Unit) = Unit
        override suspend fun deleteDownload(song: Song) = Unit
        override fun localPath(song: Song) = if (song.id == this.song.id) "/local/file.flac" else null
        override suspend fun saveQueue(queue: PlaybackQueue) = Unit
        override suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue) { scrobbles += scrobble }
        override suspend fun flushScrobbles() = 0
        override suspend fun pendingScrobbles() = scrobbles.size
        override fun now() = 1_700_000_000_000
    }
}
