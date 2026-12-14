package github.johron.grieg

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Library
import com.sun.jna.StringArray
import com.sun.jna.Structure
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.roundToLong

/** All native calls, including event polling, stay on the caller's desktop dispatcher. */
class DesktopLocalPlayer(
    private val scope: CoroutineScope,
    private val trace: (String) -> Unit = PlaybackTrace::log,
) : LocalPlayer {
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState.asStateFlow()
    private var api: MpvLibrary? = null
    private var handle: Pointer? = null
    private var closed = false
    private var loaded = false
    private var activeEntry: Long? = null
    private var awaitingStart = false
    private var pendingSeek: Long? = null
    private var positionFloor = 0L
    private var playRequested = false
    private var volume = 1f
    private val ticker = scope.launch {
        while (isActive) {
            if (!closed && handle != null) poll()
            delay(100)
        }
    }

    private fun engine(): Pointer? {
        if (closed) return null
        handle?.let { return it }
        return try {
            // The JVM adopts the desktop locale, but libmpv requires C numeric
            // formatting. Leave the user's other locale categories unchanged.
            NativeLibrary.getInstance(Platform.C_LIBRARY_NAME).getFunction("setlocale")
                .invokeString(arrayOf<Any>(if (Platform.isLinux()) 1 else 4, "C"), false)
            val mpv = Native.load("mpv", MpvLibrary::class.java)
            api = mpv
            val instance = checkNotNull(mpv.mpv_create()) { "mpv_create failed" }
            handle = instance
            for (option in desktopMpvOptions()) {
                check(mpv.mpv_set_option_string(instance, option.first, option.second) >= 0)
            }
            check(mpv.mpv_initialize(instance) >= 0) { "mpv_initialize failed" }
            command("set", "volume", (volume * 100).toString())
            instance
        } catch (e: Exception) {
            engineFailed(e)
            null
        } catch (e: UnsatisfiedLinkError) {
            engineFailed(e)
            null
        }
    }

    private fun engineFailed(error: Throwable) {
        trace("mpv initialization failed: $error")
        handle?.let { api?.mpv_terminate_destroy(it) }
        handle = null
        api = null
        mutableState.value = PlayerState(error = "Could not initialize mpv. Install libmpv and restart Grieg.")
    }

    private fun command(vararg args: String): Boolean {
        val instance = handle ?: return false
        return api!!.mpv_command(instance, StringArray(args)) >= 0
    }

    private fun number(name: String): Double? = Memory(8).use { value ->
        if (api!!.mpv_get_property(handle!!, name, MPV_FORMAT_DOUBLE, value) >= 0)
            value.getDouble(0) else null
    }

    private fun poll() {
        while (true) {
            val event = MpvEvent(api!!.mpv_wait_event(handle!!, 0.0))
            when (event.eventId) {
                MPV_EVENT_NONE -> break
                MPV_EVENT_START_FILE -> activeEntry = event.data?.getLong(0)
                MPV_EVENT_FILE_LOADED -> {
                    awaitingStart = false
                    pendingSeek?.let { command("seek", (it / 1000.0).toString(), "absolute+exact") }
                    pendingSeek = null
                }
                MPV_EVENT_END_FILE -> {
                    val data = event.data ?: continue
                    // Replacing/stopping a track also produces end-file. Never let it
                    // end the new track or consume its saved startup position.
                    if (data.getLong(8) != activeEntry) continue
                    val reason = data.getInt(0)
                    if (reason == MPV_END_FILE_REASON_EOF || reason == MPV_END_FILE_REASON_ERROR) {
                        playRequested = false
                        awaitingStart = false
                        mutableState.value = mutableState.value.copy(
                            playing = false,
                            ended = reason == MPV_END_FILE_REASON_EOF,
                            error = if (reason == MPV_END_FILE_REASON_ERROR)
                                "mpv could not open or decode this local file." else null,
                        )
                    }
                }
            }
        }
        if (!loaded || awaitingStart || mutableState.value.ended || mutableState.value.error != null) return
        val position = number("time-pos")?.let { (it * 1000).roundToLong().coerceAtLeast(0) }
        val duration = number("duration")?.let { (it * 1000).roundToLong() }?.takeIf { it > 0 }
        mutableState.value = mutableState.value.copy(
            // Cache buffering is not a user pause.
            playing = playRequested,
            // Audio-output latency can briefly put mpv's clock before the
            // requested start/seek. Do not expose that rewind to the UI/MPRIS.
            positionMs = position?.coerceAtLeast(positionFloor) ?: mutableState.value.positionMs,
            durationMs = duration ?: mutableState.value.durationMs,
        )
    }

    override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
        if (engine() == null) return
        // Drain queued notifications from the previous file before replacing it.
        poll()
        activeEntry = null
        awaitingStart = true
        pendingSeek = null
        loaded = true
        playRequested = play
        val start = positionMs.coerceAtLeast(0)
        positionFloor = start
        mutableState.value = PlayerState(playing = play, positionMs = start, durationMs = song.duration * 1000L)
        command("set", "pause", if (play) "no" else "yes")
        trace("native start position=$start play=$play")
        // Per-file start applies before decoding, including for paused restores.
        if (!command("loadfile", File(path).absolutePath, "replace", "-1", "start=${start / 1000.0}")) {
            awaitingStart = false
            playRequested = false
            mutableState.value = mutableState.value.copy(playing = false, error = "Could not open this local file.")
        }
    }

    override fun play() {
        if (closed || !loaded || playRequested) return
        playRequested = true
        command("set", "pause", "no")
        mutableState.value = mutableState.value.copy(playing = true)
    }

    override fun pause() {
        if (closed) return
        playRequested = false
        command("set", "pause", "yes")
        mutableState.value = mutableState.value.copy(playing = false)
    }

    override fun seek(positionMs: Long) {
        if (closed || !loaded) return
        val position = positionMs.coerceAtLeast(0)
        positionFloor = position
        trace("command seek position=$position opening=$awaitingStart")
        if (awaitingStart) pendingSeek = position
        else command("seek", (position / 1000.0).toString(), "absolute+exact")
        mutableState.value = mutableState.value.copy(positionMs = position)
    }

    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        if (!closed) command("set", "volume", (this.volume * 100).toString())
    }

    override fun stop() {
        if (closed) return
        loaded = false
        playRequested = false
        awaitingStart = false
        pendingSeek = null
        activeEntry = null
        command("stop")
        mutableState.value = PlayerState()
    }

    override fun close() {
        if (closed) return
        closed = true
        ticker.cancel()
        handle?.let { api?.mpv_terminate_destroy(it) }
        handle = null
        api = null
    }
}

/** Disable user configuration, video windows, scripts, and network side effects. */
internal fun desktopMpvOptions(): List<Pair<String, String>> = listOf(
    "config" to "no",
    "load-scripts" to "no",
    "video" to "no",
    "audio-display" to "no",
    "osc" to "no",
    "input-default-bindings" to "no",
    "ytdl" to "no",
    "terminal" to "no",
    "idle" to "yes",
)

internal interface MpvLibrary : Library {
    fun mpv_create(): Pointer?
    fun mpv_set_option_string(handle: Pointer, name: String, value: String): Int
    fun mpv_initialize(handle: Pointer): Int
    fun mpv_command(handle: Pointer, args: StringArray): Int
    fun mpv_get_property(handle: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
    fun mpv_terminate_destroy(handle: Pointer)
}

@Structure.FieldOrder("eventId", "error", "replyUserdata", "data")
internal class MpvEvent(pointer: Pointer) : Structure(pointer) {
    @JvmField var eventId: Int = 0
    @JvmField var error: Int = 0
    @JvmField var replyUserdata: Long = 0
    @JvmField var data: Pointer? = null
    init { read() }
}

private const val MPV_FORMAT_DOUBLE = 5
private const val MPV_EVENT_NONE = 0
private const val MPV_EVENT_START_FILE = 6
private const val MPV_EVENT_END_FILE = 7
private const val MPV_EVENT_FILE_LOADED = 8
private const val MPV_END_FILE_REASON_EOF = 0
private const val MPV_END_FILE_REASON_ERROR = 4
