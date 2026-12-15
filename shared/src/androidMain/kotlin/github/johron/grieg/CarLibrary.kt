package github.johron.grieg

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A small, offline-only tree rendered by the car host, not the phone's Compose UI. */
internal class CarCatalog(
    private val state: MusicState,
    private val artworkUri: (String) -> Uri? = { cover ->
        state.artwork[cover]?.localUri?.let(Uri::parse)?.takeIf { it.scheme in listOf("file", "content") }
    },
) {
    companion object {
        const val ROOT = "car"
        const val SHUFFLE = "shuffle"
        private fun id(kind: String, value: String) = "$kind/${Uri.encode(value)}"
    }

    private val local = state.songs.filter { it.id in state.downloaded }
    private val byId = local.associateBy { it.id }
    private val albums = local.groupBy { song ->
        // Album IDs avoid merging identically named albums by different artists.
        song.albumId.ifBlank { "${song.artist}\u0000${song.album}" }
    }
    private val artists = local.groupBy { it.artist }
    private val playlists = state.playlists.filter { it.songIds.any(byId::containsKey) }

    private fun folder(id: String, title: String, subtitle: String? = null, art: String? = null): MediaItem =
        item(id, title, subtitle, browsable = true, playable = false, art = art)

    private fun item(
        id: String, title: String, subtitle: String? = null,
        browsable: Boolean = false, playable: Boolean = true, art: String? = null,
    ): MediaItem = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle)
            .setIsBrowsable(browsable).setIsPlayable(playable)
            .setArtworkUri(art?.let(Uri::parse)?.takeIf { it.scheme in listOf("file", "content") })
            .build()
    ).build()

    private fun track(song: Song, mediaId: String = id("song", song.id)): MediaItem =
        MediaItem.Builder().setMediaId(mediaId).setMediaMetadata(
            MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
                .setAlbumTitle(song.album).setSubtitle("${song.artist} · ${song.album}")
                .setIsBrowsable(false).setIsPlayable(true)
                .setArtworkUri(artworkUri(song.coverArt)).build()
        ).build()

    fun children(parent: String): List<MediaItem>? = when (parent) {
        ROOT -> listOf(folder("device", "On device"), folder("albums", "Albums"),
            folder("artists", "Artists"), folder("playlists", "Playlists"))
        "device" -> if (local.isEmpty()) {
            listOf(item("empty", "No downloaded music", "Download music on your phone while parked",
                playable = false))
        } else {
            listOf(item(SHUFFLE, "Shuffle all", "${local.size} downloaded tracks"),
                folder("queue", "Queue"), folder("songs", "Songs"))
        }
        "songs" -> local.sortedBy { it.title.lowercase() }.map(::track)
        "albums" -> albums.entries.sortedBy { it.value.first().album.lowercase() }.map { (key, songs) ->
            val song = songs.first()
            folder(id("album", key), song.album.ifBlank { "Unknown album" }, song.artist,
                artworkUri(song.coverArt)?.toString())
        }
        "artists" -> artists.keys.sortedBy { it.lowercase() }.map {
            folder(id("artist", it), it.ifBlank { "Unknown artist" })
        }
        "playlists" -> playlists.sortedBy { it.name.lowercase() }.map {
            folder(id("playlist", it.id), it.name, "${it.songIds.count(byId::containsKey)} downloaded tracks",
                artworkUri(it.coverArt)?.toString())
        }
        "queue" -> (listOfNotNull(state.queue.current) + state.queue.upcoming).mapNotNull { entry ->
            byId[entry.songId]?.let { track(it, id("queue", entry.key)) }
        }
        else -> when (parent.substringBefore('/')) {
            "album", "artist", "playlist" -> selection(parent).takeIf { it.isNotEmpty() }?.let { songs ->
                listOf(item(id("all", parent), "Play all", "${songs.size} downloaded tracks")) +
                    songs.map { track(it, id("in", "$parent\u0000${it.id}")) }
            }
            else -> null
        }
    }

    fun selection(mediaId: String): List<Song> {
        val key = Uri.decode(mediaId.substringAfter('/', ""))
        return when (mediaId.substringBefore('/')) {
            SHUFFLE -> local
            "song" -> listOfNotNull(byId[key])
            "album" -> albums[key].orEmpty()
            "artist" -> artists[key].orEmpty()
            "playlist" -> playlists.find { it.id == key }?.songIds?.mapNotNull(byId::get).orEmpty()
            "all" -> selection(key)
            "in" -> {
                val parent = key.substringBeforeLast('\u0000')
                val songId = key.substringAfterLast('\u0000')
                val songs = selection(parent)
                val index = songs.indexOfFirst { it.id == songId }
                if (index < 0) emptyList() else songs.drop(index)
            }
            else -> emptyList()
        }
    }

    fun find(mediaId: String): MediaItem? = when {
        mediaId == ROOT -> folder(ROOT, "Grieg")
        mediaId in listOf("device", "albums", "artists", "playlists") ->
            children(ROOT)?.find { it.mediaId == mediaId }
        mediaId in listOf("songs", "queue", SHUFFLE, "empty") ->
            children("device")?.find { it.mediaId == mediaId }
        mediaId.startsWith("queue/") -> children("queue")?.find { it.mediaId == mediaId }
        mediaId.startsWith("album/") -> children("albums")?.find { it.mediaId == mediaId }
        mediaId.startsWith("artist/") -> children("artists")?.find { it.mediaId == mediaId }
        mediaId.startsWith("playlist/") -> children("playlists")?.find { it.mediaId == mediaId }
        else -> selection(mediaId).firstOrNull()?.let { track(it, mediaId) }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class CarLibraryCallback(
    private val music: MusicController,
    private val scope: CoroutineScope,
    private val artworkUri: (String) -> Uri?,
) : MediaLibrarySession.Callback {
    private fun catalog() = CarCatalog(music.state.value, artworkUri)
    private val browsedParents = mutableSetOf<String>()
    private var observing = false

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        // No search endpoint or voice-query resolution is exposed.
        val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .remove(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH)
            .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT).build()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(commands).build()
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        if (!observing) {
            observing = true
            scope.launch {
                // Exclude position ticks, but refresh visible lists after restore/downloads/queue edits.
                music.state.map { listOf(it.ready, it.songs, it.downloaded, it.playlists, it.artwork,
                    it.queue.current?.key, it.queue.upcoming) }.distinctUntilChanged().collect {
                    val catalog = catalog()
                    browsedParents.toList().forEach { parent ->
                        session.notifyChildrenChanged(parent, catalog.children(parent)?.size ?: 0, null)
                    }
                }
            }
        }
        val extras = Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", false)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1) // List, not dense grids.
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
        }
        return Futures.immediateFuture(LibraryResult.ofItem(catalog().find(CarCatalog.ROOT)!!,
            LibraryParams.Builder().setOffline(true).setExtras(extras).build()))
    }

    private fun <T> whenReady(block: (CarCatalog) -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        val job = scope.launch {
            try {
                music.state.first { it.ready }
                future.set(block(catalog()))
            } catch (e: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        future.addListener({ if (future.isCancelled) job.cancel() }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        return future
    }

    override fun onGetChildren(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
        page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = whenReady { catalog ->
        val children = catalog.children(parentId)
        if (children == null || page < 0 || pageSize < 1) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        else {
            browsedParents.add(parentId)
            val start = (page.toLong() * pageSize).coerceAtMost(children.size.toLong()).toInt()
            val end = (start.toLong() + pageSize).coerceAtMost(children.size.toLong()).toInt()
            LibraryResult.ofItemList(children.subList(start, end), params)
        }
    }

    override fun onGetItem(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = whenReady { catalog ->
        catalog.find(mediaId)?.let { LibraryResult.ofItem(it, null) }
            ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
        startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = whenReady { catalog ->
        // Resolve only known catalog IDs; ignore caller-supplied URIs and reject voice queries.
        require(mediaItems.isNotEmpty() && mediaItems.all { it.requestMetadata.searchQuery == null })
        val resolved = mediaItems.map { item ->
            requireNotNull(catalog.find(item.mediaId)?.takeIf { it.mediaMetadata.isPlayable == true })
        }
        MediaSession.MediaItemsWithStartPosition(resolved, startIndex, startPositionMs)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> =
        Futures.immediateFailedFuture(UnsupportedOperationException("Select music from the on-device library."))
}
