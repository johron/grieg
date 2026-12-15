package github.johron.grieg

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Process-scoped so playback and the queue survive activity recreation. */
object AndroidMusic {
    private var instance: MusicController? = null
    internal lateinit var audio: AndroidLocalPlayer
        private set
    internal fun cachedArtwork(cover: String): String? = instance?.state?.value?.artwork?.get(cover)?.localUri

    fun controller(context: Context): MusicController {
        instance?.let { return it }
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        audio = AndroidLocalPlayer(app, scope)
        val root = File(app.filesDir, "music")
        val wifi = WifiOnlyConnections(app)
        return MusicController(SubsonicRepository(root, audioStorage = AndroidAudioStorage(app, root),
            openConnection = wifi::open), audio, scope).also {
            instance = it
            audio.onNext = it::next
            audio.onPrevious = it::previous
            audio.onSelect = { items, index ->
                val catalog = CarCatalog(it.state.value)
                val selected = items.getOrNull(index.coerceAtLeast(0))
                val id = selected?.mediaId.orEmpty()
                if (id.startsWith("queue/")) {
                    it.playQueueEntry(android.net.Uri.decode(id.removePrefix("queue/")))
                } else {
                    val songs = items.drop(index.coerceAtLeast(0)).flatMap { item -> catalog.selection(item.mediaId) }
                    if (songs.isNotEmpty()) it.playAll(songs, shuffle = id == CarCatalog.SHUFFLE)
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AndroidLocalPlayer(private val context: Context, scope: CoroutineScope) : LocalPlayer {
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState.asStateFlow()
    var onNext: () -> Unit = {}
    var onPrevious: () -> Unit = {}
    var onSelect: (List<MediaItem>, Int) -> Unit = { _, _ -> }
    private val engine = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context,
            DataSource.Factory {
                object : DataSource {
                    override fun addTransferListener(listener: androidx.media3.datasource.TransferListener) {}
                    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long =
                        throw java.io.IOException("Playback is local-only. Network media is disabled.")
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        throw java.io.IOException("Network media is disabled.")
                    override fun getUri(): android.net.Uri? = null
                    override fun close() {}
                }
            })))
        .build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_LOCAL)
        addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()
            override fun onPlayerError(error: PlaybackException) {
                mutableState.value = mutableState.value.copy(
                    playing = false, error = "Cannot play this file: ${error.errorCodeName}",
                )
            }
        })
    }
    internal val sessionPlayer: Player = object : ForwardingPlayer(engine) {
        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS).add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()
        override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
        override fun seekToNext() = onNext()
        override fun seekToNextMediaItem() = onNext()
        override fun seekToPrevious() = onPrevious()
        override fun seekToPreviousMediaItem() = onPrevious()
        // All external selections go through MusicController, which owns the persisted
        // queue and verifies downloads. Never let a remote controller supply a URI.
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
            onSelect(mediaItems, startIndex)
        override fun setMediaItems(mediaItems: List<MediaItem>) = onSelect(mediaItems, 0)
        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) = onSelect(mediaItems, 0)
        override fun setMediaItem(mediaItem: MediaItem) = onSelect(listOf(mediaItem), 0)
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = onSelect(listOf(mediaItem), 0)
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = onSelect(listOf(mediaItem), 0)
    }
    private val ticker = scope.launch {
        while (isActive) {
            publish()
            delay(250)
        }
    }

    private fun publish() {
        mutableState.value = mutableState.value.copy(
            playing = engine.isPlaying,
            positionMs = engine.currentPosition.coerceAtLeast(0),
            durationMs = engine.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
            ended = engine.playbackState == Player.STATE_ENDED,
        )
    }

    private fun startService() {
        val intent = Intent(context, GriegPlaybackService::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
        else context.startService(intent)
    }

    override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
        require(path.startsWith("content://") || File(path).isAbsolute) { "Playback requires a local audio file." }
        if (play) startService()
        mutableState.value = PlayerState()
        engine.setMediaItem(
            MediaItem.Builder().setUri(if (path.startsWith("content://")) android.net.Uri.parse(path) else android.net.Uri.fromFile(File(path))).setMediaId(song.id)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album).build())
                .build(),
            positionMs,
        )
        engine.prepare()
        engine.playWhenReady = play
    }
    override fun play() {
        startService()
        if (engine.playerError != null) engine.prepare()
        engine.play()
    }
    override fun pause() = engine.pause()
    override fun seek(positionMs: Long) = engine.seekTo(positionMs)
    override fun setVolume(volume: Float) { engine.volume = volume.coerceIn(0f, 1f) }
    override fun setArtwork(uri: String?) {
        val item = engine.currentMediaItem ?: return
        val artwork = uri?.let(android.net.Uri::parse)
        require(artwork == null || artwork.scheme in listOf("file", "content")) { "Artwork must be cached locally." }
        if (item.mediaMetadata.artworkUri == artwork) return
        engine.replaceMediaItem(engine.currentMediaItemIndex, item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(artwork).build()).build())
    }
    override fun stop() {
        engine.stop()
        engine.clearMediaItems()
        mutableState.value = PlayerState()
    }
    override fun close() {
        ticker.cancel()
        engine.release()
    }
}

class GriegPlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onCreate() {
        super.onCreate()
        val controller = AndroidMusic.controller(this)
        val builder = MediaLibrarySession.Builder(this, AndroidMusic.audio.sessionPlayer,
            CarLibraryCallback(controller, serviceScope) { cover ->
                controller.state.value.artwork[cover]?.localUri?.let {
                    android.net.Uri.Builder().scheme("content").authority("$packageName.car.artwork")
                        .appendPath(cover).build()
                }
            })
        packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        session = builder.build().also {
            // Playback is driven directly by AndroidLocalPlayer, not a bound MediaController.
            // onGetSession alone only registers the session when a controller connects.
            // Register now so Media3 observes playback and publishes the media notification.
            addSession(it)
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Removing the activity from Recents must not interrupt ongoing local playback.
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }
    override fun onDestroy() {
        serviceScope.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }
}
