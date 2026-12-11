package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.component.AudioPlayerComponent
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File

class DesktopLocalPlayer(private val scope: CoroutineScope) : LocalPlayer {
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState.asStateFlow()
    private var component: AudioPlayerComponent? = null
    private var factory: MediaPlayerFactory? = null
    private var initialSeek: Long? = null
    private var awaitingStart = false
    private var volume = 1f
    private val ticker = scope.launch {
        while (isActive) {
            component?.mediaPlayer()?.let { player ->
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
        component?.let { return it.mediaPlayer() }
        return try {
            NativeDiscovery().discover()
            val mediaFactory = MediaPlayerFactory("--no-video", "--no-metadata-network-access", "--quiet")
            factory = mediaFactory
            val audio = AudioPlayerComponent(mediaFactory)
            audio.mediaPlayer().events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun finished(mediaPlayer: MediaPlayer) {
                    mutableState.value = mutableState.value.copy(playing = false, ended = true)
                }
                override fun error(mediaPlayer: MediaPlayer) {
                    mutableState.value = mutableState.value.copy(playing = false,
                        error = "VLC could not decode this local file.")
                }
                override fun playing(mediaPlayer: MediaPlayer) {
                    // vlcj callbacks run on VLC threads; native calls must be dispatched off them.
                    scope.launch {
                        initialSeek?.let { mediaPlayer.controls().setTime(it) }
                        initialSeek = null
                        awaitingStart = false
                    }
                }
            })
            component = audio
            audio.mediaPlayer().audio().setVolume((volume * 100).toInt())
            audio.mediaPlayer()
        } catch (_: Exception) {
            mutableState.value = PlayerState(error = "Install VLC (libvlc) to enable local playback, then restart Grieg.")
            null
        } catch (_: UnsatisfiedLinkError) {
            mutableState.value = PlayerState(error = "VLC libraries were not found. Install VLC and restart Grieg.")
            null
        }
    }

    override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
        val player = engine() ?: return
        player.controls().stop()
        mutableState.value = PlayerState(positionMs = positionMs, durationMs = song.duration * 1000L)
        initialSeek = positionMs
        awaitingStart = true
        if (play) player.media().play(File(path).absolutePath)
        else player.media().prepare(File(path).absolutePath)
    }
    override fun play() {
        if (awaitingStart) component?.mediaPlayer()?.controls()?.play()
        else component?.mediaPlayer()?.controls()?.setPause(false)
    }
    override fun pause() {
        component?.mediaPlayer()?.controls()?.setPause(true)
    }
    override fun seek(positionMs: Long) {
        if (awaitingStart) initialSeek = positionMs
        component?.mediaPlayer()?.controls()?.setTime(positionMs)
    }
    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        component?.mediaPlayer()?.audio()?.setVolume((this.volume * 100).toInt())
    }
    override fun stop() {
        component?.mediaPlayer()?.controls()?.stop()
        awaitingStart = false
        mutableState.value = PlayerState()
    }
    override fun close() {
        ticker.cancel()
        component?.release()
        component = null
        factory?.release()
        factory = null
    }
}
