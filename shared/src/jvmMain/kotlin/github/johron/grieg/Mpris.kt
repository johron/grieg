package github.johron.grieg

import kotlinx.coroutines.*
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant
import kotlin.math.abs
import java.io.File
import java.net.URI

private const val MPRIS_PATH = "/org/mpris/MediaPlayer2"
private const val ROOT_INTERFACE = "org.mpris.MediaPlayer2"
private const val PLAYER_INTERFACE = "org.mpris.MediaPlayer2.Player"

interface MetadataType : TypeRef<Map<String, Variant<*>>>
interface StringArrayType : TypeRef<List<String>>

@DBusInterfaceName(ROOT_INTERFACE)
@DBusProperty(name = "Identity", type = String::class, access = Access.READ)
@DBusProperty(name = "CanQuit", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanRaise", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "HasTrackList", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "DesktopEntry", type = String::class, access = Access.READ)
@DBusProperty(name = "SupportedUriSchemes", type = StringArrayType::class, access = Access.READ)
@DBusProperty(name = "SupportedMimeTypes", type = StringArrayType::class, access = Access.READ)
interface MprisRoot : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName(PLAYER_INTERFACE)
@DBusProperty(name = "PlaybackStatus", type = String::class, access = Access.READ)
@DBusProperty(name = "Metadata", type = MetadataType::class, access = Access.READ)
@DBusProperty(name = "Volume", type = Double::class)
@DBusProperty(name = "Position", type = Long::class, access = Access.READ)
@DBusProperty(name = "Rate", type = Double::class)
@DBusProperty(name = "MinimumRate", type = Double::class, access = Access.READ)
@DBusProperty(name = "MaximumRate", type = Double::class, access = Access.READ)
@DBusProperty(name = "CanPlay", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanPause", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanGoNext", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanGoPrevious", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanSeek", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanControl", type = Boolean::class, access = Access.READ)
interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(offset: Long)
    fun SetPosition(trackId: DBusPath, position: Long)
    fun OpenUri(uri: String)

    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

/** D-Bus worker threads dispatch player mutations onto the Compose/UI scope. */
class Mpris(
    private val controller: MusicController,
    private val scope: CoroutineScope,
    private val raise: () -> Unit,
    private val quit: () -> Unit,
    private val busName: String = "org.mpris.MediaPlayer2.grieg",
) : MprisRoot, MprisPlayer, Properties, AutoCloseable {
    @Volatile private var connection: DBusConnection? = null
    @Volatile private var closed = false
    private var observer: Job? = null
    override fun getObjectPath() = MPRIS_PATH
    override fun isRemote() = false

    suspend fun start() {
        if (closed) return
        try {
            withContext(Dispatchers.IO) {
                val bus = DBusConnectionBuilder.forSessionBus().withShared(false).build()
                try {
                    bus.exportObject(MPRIS_PATH, this@Mpris)
                    bus.requestBusName(busName)
                    synchronized(this@Mpris) {
                        if (closed) bus.close() else connection = bus
                    }
                } catch (e: Exception) {
                    bus.close()
                    throw e
                }
            }
            if (closed) return
            controller.reportIntegrations(mpris = "Connected · media keys and desktop controls")
            observer = scope.launch(Dispatchers.IO) {
                var previous: MusicState? = null
                var previousProperties = emptyMap<String, Variant<*>>()
                controller.state.collect { state ->
                    val properties = playerProperties(state).filterKeys { it != "Position" }
                    val changed = properties.filter { (key, value) -> previousProperties[key]?.value != value.value }
                    try {
                        if (changed.isNotEmpty()) connection?.sendMessage(
                            Properties.PropertiesChanged(MPRIS_PATH, PLAYER_INTERFACE, changed, emptyList()))
                        previous?.let { old ->
                            if (old.queue.current == state.queue.current &&
                                abs(state.player.positionMs - old.player.positionMs) > 1500) {
                                connection?.sendMessage(MprisPlayer.Seeked(MPRIS_PATH, state.player.positionMs * 1000))
                            }
                        }
                    } catch (e: Exception) {
                        controller.reportIntegrations(mpris = "D-Bus unavailable: ${e.message}")
                    }
                    previousProperties = properties
                    previous = state
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) { close(); throw e }
            controller.reportIntegrations(mpris = "Unavailable: ${e.message}")
        }
    }

    private fun dispatch(command: String, action: () -> Unit) {
        PlaybackTrace.log("mpris $command")
        scope.launch { action() }
    }
    override fun Raise() = dispatch("Raise", raise)
    override fun Quit() = dispatch("Quit", quit)
    override fun Next() = dispatch("Next", controller::next)
    override fun Previous() = dispatch("Previous", controller::previous)
    override fun Pause() = dispatch("Pause", controller::pausePlayback)
    override fun PlayPause() = dispatch("PlayPause", controller::togglePlayback)
    override fun Stop() = dispatch("Stop", controller::stopPlayback)
    override fun Play() = dispatch("Play", controller::resumePlayback)
    override fun Seek(offset: Long) = dispatch("Seek offset=$offset") { controller.seekBy(offset / 1000) }
    override fun SetPosition(trackId: DBusPath, position: Long) = dispatch("SetPosition position=$position") {
        val state = controller.state.value
        val duration = state.player.durationMs.takeIf { it > 0 }
            ?: (state.songs.find { it.id == state.queue.current?.songId }?.duration ?: 0) * 1000L
        if (trackId == trackPath(state) && position >= 0 && position / 1000 <= duration) controller.seek(position / 1000)
    }
    override fun OpenUri(uri: String) { throw DBusExecutionException("Grieg plays downloaded library tracks only.") }

    @Suppress("UNCHECKED_CAST")
    override fun <A : Any?> Get(interfaceName: String, propertyName: String): A =
        // Preserve the explicit signature, especially Metadata's a{sv}. Unwrapping here
        // makes dbus-java infer MapBuilder's runtime type and Properties.Get fails.
        (GetAll(interfaceName)[propertyName] ?: throw DBusExecutionException("Unknown property: $propertyName")) as A

    override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {
        if (interfaceName != PLAYER_INTERFACE) throw DBusExecutionException("Read-only interface")
        val raw = if (value is Variant<*>) value.value else value
        when (propertyName) {
            "Volume" -> {
                val volume = (raw as? Number)?.toDouble()?.takeIf { it.isFinite() }
                    ?: throw DBusExecutionException("Volume must be a finite number.")
                dispatch("Volume=$volume") { controller.setVolume(volume.toFloat()) }
            }
            "Rate" -> if ((raw as? Number)?.toDouble() != 1.0) throw DBusExecutionException("Only normal playback speed is supported.")
            else -> throw DBusExecutionException("Read-only or unknown property: $propertyName")
        }
    }

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> = when (interfaceName) {
        ROOT_INTERFACE -> mapOf(
            "Identity" to Variant("Grieg"), "CanQuit" to Variant(true), "CanRaise" to Variant(true),
            "HasTrackList" to Variant(false), "DesktopEntry" to Variant("github.johron.grieg"),
            "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
            "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
        )
        PLAYER_INTERFACE -> playerProperties(controller.state.value)
        else -> throw DBusExecutionException("Unknown interface: $interfaceName")
    }

    private fun trackPath(state: MusicState) = DBusPath(state.queue.current?.let {
        "$MPRIS_PATH/track/${storageHash(it.key)}"
    } ?: "$MPRIS_PATH/TrackList/NoTrack")

    private fun playerProperties(state: MusicState): Map<String, Variant<*>> {
        val song = state.songs.find { it.id == state.queue.current?.songId }
        val metadata = if (song == null) emptyMap() else buildMap<String, Variant<*>> {
            putAll(mapOf(
            "mpris:trackid" to Variant(trackPath(state)),
            "mpris:length" to Variant((state.player.durationMs.takeIf { it > 0 } ?: song.duration * 1000L) * 1000L),
            "xesam:title" to Variant(song.title),
            "xesam:artist" to Variant(listOf(song.artist), "as"),
            "xesam:album" to Variant(song.album),
            ))
            state.artwork[song.coverArt]?.localUri?.let { uri ->
                // DMS/Dux strips "file://" before reading the image. java.io.File.toURI()
                // emits "file:/...", which Qt accepts but that shell treats as a filename.
                val artUrl = runCatching {
                    val parsed = URI(uri)
                    if (parsed.scheme == "file") File(parsed).toPath().toUri().toASCIIString() else uri
                }.getOrDefault(uri)
                put("mpris:artUrl", Variant(artUrl))
            }
        }
        return mapOf(
            "PlaybackStatus" to Variant(if (song == null) "Stopped" else if (state.player.playing) "Playing" else "Paused"),
            "Metadata" to Variant(metadata, "a{sv}"),
            "Volume" to Variant(state.settings.volume.toDouble()),
            "Position" to Variant(state.player.positionMs * 1000),
            "Rate" to Variant(1.0), "MinimumRate" to Variant(1.0), "MaximumRate" to Variant(1.0),
            "CanPlay" to Variant(song != null || state.queue.upcoming.isNotEmpty()),
            "CanPause" to Variant(song != null), "CanSeek" to Variant(song != null),
            "CanGoNext" to Variant(state.queue.upcoming.isNotEmpty()),
            "CanGoPrevious" to Variant(song != null || state.queue.history.isNotEmpty()), "CanControl" to Variant(true),
        )
    }

    override fun close() {
        val bus = synchronized(this) {
            closed = true
            observer?.cancel()
            connection.also { connection = null }
        }
        runCatching { bus?.close() }
    }
}
