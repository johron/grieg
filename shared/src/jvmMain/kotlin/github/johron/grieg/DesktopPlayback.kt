package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File

class DesktopLocalPlayer(
    private val scope: CoroutineScope,
    private val trace: (String) -> Unit = PlaybackTrace::log,
) : LocalPlayer {
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState.asStateFlow()
    private var player: MediaPlayer? = null
    private var factory: MediaPlayerFactory? = null
    private var listener: MediaPlayerEventAdapter? = null
    private var generation = 0L
    private var closed = false
    // Only explicit seeks made while VLC is opening need a post-start seek.
    private var pendingStartSeek: Long? = null
    private var startupPositionFloor: Long? = null
    private var awaitingStart = false
    private var playRequested = false
    private var startIssued = false
    private var volume = 1f
    private var lastNativeState: State? = null
    private var lastNativeTime = 0L
    private val ticker = scope.launch {
        while (isActive) {
            player?.takeUnless { closed }?.let { player ->
                val status = player.status()
                val nativeState = status.state()
                val time = status.time()
                if (nativeState != lastNativeState || time < lastNativeTime - 100) {
                    trace("poll generation=$generation state=$nativeState time=$time previous=$lastNativeTime requested=$playRequested opening=$awaitingStart")
                }
                lastNativeState = nativeState
                lastNativeTime = time
                val floor = startupPositionFloor
                if (floor != null && time >= floor) startupPositionFloor = null
                mutableState.value = mutableState.value.copy(
                    // Buffering is not a user pause. isPlaying flips false during VLC
                    // buffering and made MPRIS/UI alternate Playing/Paused spuriously.
                    playing = desktopReportsPlaying(playRequested, nativeState, mutableState.value),
                    // libVLC can report time=0 briefly before applying :start-time.
                    // Do not publish that transient reset to the UI/MPRIS.
                    positionMs = if (awaitingStart || time < 0 || (floor != null && time < floor) ||
                        ((nativeState == State.BUFFERING || nativeState == State.OPENING) &&
                            time < mutableState.value.positionMs))
                        mutableState.value.positionMs else time,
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
                dispatch {
                    trace("event generation=$expected finished")
                    playRequested = false
                    startIssued = false
                    mutableState.value = mutableState.value.copy(playing = false, ended = true)
                }
            }
            override fun error(mediaPlayer: MediaPlayer) {
                dispatch {
                    trace("event generation=$expected error")
                    playRequested = false
                    startIssued = false
                    awaitingStart = false
                    mutableState.value = mutableState.value.copy(playing = false,
                        error = "VLC could not decode this local file.")
                }
            }
            override fun playing(mediaPlayer: MediaPlayer) {
                // vlcj callbacks run on VLC threads; native calls must be dispatched off them.
                dispatch {
                    trace("event generation=$expected playing pendingSeek=$pendingStartSeek requested=$playRequested")
                    val pending = pendingStartSeek
                    pendingStartSeek = null
                    awaitingStart = false
                    pending?.let { mediaPlayer.controls().setTime(it) }
                    // Pause may have been requested before VLC finished opening.
                    if (!playRequested) mediaPlayer.controls().setPause(true)
                    mutableState.value = mutableState.value.copy(playing = playRequested)
                }
            }
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) {
                if (newCache == 0f || newCache >= 100f) dispatch {
                    trace("event generation=$expected buffering=$newCache")
                }
            }
            override fun paused(mediaPlayer: MediaPlayer) {
                dispatch {
                    trace("event generation=$expected paused requested=$playRequested")
                }
            }
            override fun stopped(mediaPlayer: MediaPlayer) {
                dispatch { trace("event generation=$expected stopped") }
            }
        }
        player.events().addMediaPlayerEventListener(listener)
    }

    override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
        val player = engine() ?: return
        detachListener()
        trace("command load generation=$generation format=${song.suffix.filter(Char::isLetterOrDigit).take(8)} position=$positionMs play=$play")
        player.controls().stop()
        playRequested = play
        startIssued = false
        mutableState.value = PlayerState(playing = play, positionMs = positionMs, durationMs = song.duration * 1000L)
        pendingStartSeek = null
        startupPositionFloor = positionMs.takeIf { it > 0 }
        awaitingStart = true
        attachListener(player)
        val options = desktopMediaOptions(positionMs)
        val prepared = player.media().prepare(File(path).absolutePath, *options)
        if (!prepared) {
            awaitingStart = false
            playRequested = false
            mutableState.value = mutableState.value.copy(error = "Could not open this local file.")
        } else if (play) {
            startIssued = true
            trace("native start generation=$generation")
            player.controls().play()
        }
    }
    override fun play() {
        if (closed) return
        trace("command play generation=$generation opening=$awaitingStart issued=$startIssued requested=$playRequested")
        if (playRequested && startIssued && mutableState.value.playing) return
        val native = player ?: return
        playRequested = true
        mutableState.value = mutableState.value.copy(playing = true)
        if (awaitingStart) {
            if (!startIssued) {
                startIssued = true
                trace("native start generation=$generation")
                native.controls().play()
            } else native.controls().setPause(false)
        } else native.controls().setPause(false)
    }
    override fun pause() {
        if (closed) return
        trace("command pause generation=$generation")
        playRequested = false
        mutableState.value = mutableState.value.copy(playing = false)
        player?.controls()?.setPause(true)
    }
    override fun seek(positionMs: Long) {
        trace("command seek generation=$generation position=$positionMs opening=$awaitingStart")
        startupPositionFloor = null
        if (awaitingStart) pendingStartSeek = positionMs.coerceAtLeast(0)
        if (!closed && !awaitingStart) player?.controls()?.setTime(positionMs)
    }
    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        if (!closed) player?.audio()?.setVolume((this.volume * 100).toInt())
    }
    override fun stop() {
        if (closed) return
        trace("command stop generation=$generation")
        detachListener()
        playRequested = false
        startIssued = false
        player?.controls()?.stop()
        awaitingStart = false
        pendingStartSeek = null
        startupPositionFloor = null
        mutableState.value = PlayerState()
    }
    override fun close() {
        if (closed) return
        closed = true
        trace("command close generation=$generation")
        ticker.cancel()
        detachListener()
        try { player?.release() } finally {
            player = null
            factory?.release()
            factory = null
        }
    }

}

/** Resume before decoding begins, rather than replaying the intro and seeking after Playing. */
internal fun desktopMediaOptions(positionMs: Long): Array<String> = buildList {
    add(":no-video")
    add(":no-spu")
    if (positionMs > 0) add(":start-time=${positionMs / 1000.0}")
}.toTypedArray()

internal fun desktopReportsPlaying(requested: Boolean, nativeState: State, previous: PlayerState): Boolean =
    requested && nativeState != State.PAUSED && nativeState != State.ENDED && nativeState != State.ERROR &&
        !previous.ended && previous.error == null
