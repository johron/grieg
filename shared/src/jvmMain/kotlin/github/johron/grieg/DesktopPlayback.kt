package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File

class DesktopLocalPlayer(private val scope: CoroutineScope) : LocalPlayer {
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState.asStateFlow()
    private var player: MediaPlayer? = null
    private var factory: MediaPlayerFactory? = null
    private var listener: MediaPlayerEventAdapter? = null
    private var generation = 0L
    private var closed = false
    private var initialSeek: Long? = null
    private var awaitingStart = false
    private var volume = 1f
    private val ticker = scope.launch {
        while (isActive) {
            player?.takeUnless { closed }?.let { player ->
                val status = player.status()
                mutableState.value = mutableState.value.copy(
                    playing = status.isPlaying,
                    positionMs = if (awaitingStart) mutableState.value.positionMs else status.time().coerceAtLeast(0),
                    durationMs = status.length().takeIf { it > 0 } ?: mutableState.value.durationMs,
                )
            }
            delay(250)
        }
    }

    private fun engine(): MediaPlayer? {
        if (closed) return null
        player?.let { return it }
        return try {
            NativeDiscovery().discover()
            // Ignore the user's VLC configuration (visualizers/interfaces can create native windows).
            val mediaFactory = MediaPlayerFactory("--ignore-config", "--intf=dummy", "--no-video",
                "--no-spu", "--no-osd", "--no-metadata-network-access", "--audio-visual=none", "--quiet")
            factory = mediaFactory
            mediaFactory.mediaPlayers().newMediaPlayer().also {
                player = it
                it.audio().setVolume((volume * 100).toInt())
            }
        } catch (e: Exception) {
            e.printStackTrace()
            factory?.release()
            factory = null
            mutableState.value = PlayerState(error = "Install VLC (libvlc) to enable local playback, then restart Grieg.")
            null
        } catch (e: UnsatisfiedLinkError) {
            e.printStackTrace()
            mutableState.value = PlayerState(error = "VLC libraries were not found. Install VLC and restart Grieg.")
            null
        }
    }

    private fun detachListener() {
        generation++
        listener?.let { player?.events()?.removeMediaPlayerEventListener(it) }
        listener = null
    }

    private fun attachListener(player: MediaPlayer) {
        val expected = generation
        fun dispatch(action: () -> Unit) {
            scope.launch { if (!closed && generation == expected) action() }
        }
        listener = object : MediaPlayerEventAdapter() {
                override fun finished(mediaPlayer: MediaPlayer) {
                    dispatch { mutableState.value = mutableState.value.copy(playing = false, ended = true) }
                }
                override fun error(mediaPlayer: MediaPlayer) {
                    dispatch {
                        awaitingStart = false
                        mutableState.value = mutableState.value.copy(playing = false,
                            error = "VLC could not decode this local file.")
                    }
                }
                override fun playing(mediaPlayer: MediaPlayer) {
                    // vlcj callbacks run on VLC threads; native calls must be dispatched off them.
                    dispatch {
                        initialSeek?.let { mediaPlayer.controls().setTime(it) }
                        initialSeek = null
                        awaitingStart = false
                    }
                }
        }
        player.events().addMediaPlayerEventListener(listener)
    }

    override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
        val player = engine() ?: return
        detachListener()
        player.controls().stop()
        mutableState.value = PlayerState(positionMs = positionMs, durationMs = song.duration * 1000L)
        initialSeek = positionMs
        awaitingStart = true
        attachListener(player)
        val prepared = player.media().prepare(File(path).absolutePath, ":no-video", ":no-spu")
        if (!prepared) {
            awaitingStart = false
            mutableState.value = mutableState.value.copy(error = "Could not open this local file.")
        } else if (play) player.controls().play()
    }
    override fun play() {
        if (closed) return
        if (awaitingStart) player?.controls()?.play()
        else player?.controls()?.setPause(false)
    }
    override fun pause() {
        if (!closed) player?.controls()?.setPause(true)
    }
    override fun seek(positionMs: Long) {
        if (awaitingStart) initialSeek = positionMs
        if (!closed && !awaitingStart) player?.controls()?.setTime(positionMs)
    }
    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        if (!closed) player?.audio()?.setVolume((this.volume * 100).toInt())
    }
    override fun stop() {
        if (closed) return
        detachListener()
        player?.controls()?.stop()
        awaitingStart = false
        initialSeek = null
        mutableState.value = PlayerState()
    }
    override fun close() {
        if (closed) return
        closed = true
        ticker.cancel()
        detachListener()
        try { player?.release() } finally {
            player = null
            factory?.release()
            factory = null
        }
    }
}
