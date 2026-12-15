package github.johron.grieg

import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CarCatalogTest {
    private val first = Song("one/雪", "First", "Artist", "Album", 180, "flac", albumId = "album/1")
    private val second = first.copy(id = "two", title = "Second")
    private val remote = first.copy(id = "remote", title = "Not downloaded", artist = "Remote artist")
    private val state = MusicState(ready = true, songs = listOf(first, second, remote),
        downloaded = setOf(first.id, second.id),
        playlists = listOf(Playlist("mix/雪", "Driving", listOf(second.id, remote.id, first.id)),
            Playlist("remote", "Unavailable", listOf(remote.id))),
        queue = PlaybackQueue(QueueEntry("current", first.id), listOf(QueueEntry("next/雪", second.id))))

    @Test fun rootHasFourSimpleBrowseDestinations() {
        val root = CarCatalog(state).children(CarCatalog.ROOT)!!
        assertEquals(listOf("On device", "Albums", "Artists", "Playlists"), root.map { it.mediaMetadata.title })
        assertTrue(root.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
    }

    @Test fun onlyDownloadedMusicIsDiscoverableOrResolvable() {
        val catalog = CarCatalog(state)
        assertEquals(2, catalog.children("songs")!!.size)
        assertEquals(1, catalog.children("artists")!!.size)
        assertEquals(1, catalog.children("playlists")!!.size)
        assertNull(catalog.find("song/remote"))
        assertTrue(catalog.selection("https://example.org/audio").isEmpty())
        assertEquals(listOf(first, second), catalog.selection(CarCatalog.SHUFFLE))
    }

    @Test fun albumSelectionQueuesRemainingTracksAndPlayAll() {
        val catalog = CarCatalog(state)
        val album = catalog.children("albums")!!.single()
        val tracks = catalog.children(album.mediaId)!!
        assertEquals("Play all", tracks.first().mediaMetadata.title)
        assertEquals(listOf(first, second), catalog.selection(tracks.first().mediaId))
        assertEquals(listOf(second), catalog.selection(tracks.last().mediaId))
        assertEquals(first.title, catalog.find(tracks[1].mediaId)!!.mediaMetadata.title)
    }

    @Test fun playlistsKeepOrderAndSkipUnavailableTracks() {
        val catalog = CarCatalog(state)
        val playlist = catalog.children("playlists")!!.single()
        assertEquals(listOf(second, first), catalog.selection(playlist.mediaId))
    }

    @Test fun queueIdsPreserveEntryKeys() {
        val queue = CarCatalog(state).children("queue")!!
        assertEquals("next/雪", Uri.decode(queue.last().mediaId.removePrefix("queue/")))
        assertEquals(second.title, queue.last().mediaMetadata.title)
    }

    @Test fun emptyLibraryExplainsPhoneSetupWithoutPlayableActions() {
        val items = CarCatalog(MusicState()).children("device")!!
        assertEquals(1, items.size)
        assertEquals(false, items.single().mediaMetadata.isPlayable)
        assertTrue(items.single().mediaMetadata.subtitle.toString().contains("phone"))
    }

    @Test fun artworkNeverUsesNetworkUrls() {
        val catalog = CarCatalog(state.copy(artwork = mapOf("" to Artwork("https://example.org/art"))))
        assertNull(catalog.children("songs")!!.first().mediaMetadata.artworkUri)
    }
}
