package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.Properties
import org.junit.Assume.assumeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.file.Files
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class DesktopIntegrationsTest {
    private val song = Song("one", "Track", "Artist", "Album", 120, "flac", coverArt = "cover", albumId = "album")

    @Test
    fun discordPrivacyPauseAndTimestampOptions() {
        val settings = AppSettings(discord = DiscordSettings(enabled = true, applicationId = "123456789012345678",
            imageUrl = "https://example.com/art.png", buttonLabel = "Library", buttonUrl = "https://example.com"))
        val state = MusicState(songs = listOf(song), queue = PlaybackQueue(QueueEntry("one", song.id)),
            settings = settings, player = PlayerState(playing = true, positionMs = 30_000, durationMs = 120_000))
        val activity = assertNotNull(discordActivity(state, 1_700_000_000_000))
        assertEquals(2, activity["type"]?.jsonPrimitive?.int)
        assertEquals("Track", activity["details"]?.jsonPrimitive?.content)
        assertEquals("Artist", activity["state"]?.jsonPrimitive?.content)
        assertEquals("Album", activity["assets"]?.jsonObject?.get("large_text")?.jsonPrimitive?.content)
        assertEquals(1_699_999_970_000, activity["timestamps"]?.jsonObject?.get("start")?.jsonPrimitive?.long)
        assertNull(discordActivity(state.copy(player = PlayerState()), 0))
        val paused = state.copy(player = PlayerState(), settings = settings.copy(discord = settings.discord.copy(showWhenPaused = true)))
        assertNull(discordActivity(paused, 0)?.get("timestamps"))
        val hidden = assertNotNull(discordActivity(state.copy(settings = settings.copy(discord = settings.discord.copy(hideDetails = true))), 0))
        assertEquals("Local music", hidden["details"]?.jsonPrimitive?.content)
        assertFalse(hidden.toString().contains("Artist"))
        assertFalse(hidden.toString().contains("Album"))
        assertNull(hidden["timestamps"])
        assertNull(discordActivity(state.copy(settings = AppSettings()), 0))
    }

    @Test
    fun discordUsesPublicCoversAndNeverLocalFilesOrPrivateCoverInPrivacyMode() {
        val state = MusicState(songs = listOf(song), queue = PlaybackQueue(QueueEntry("one", song.id)),
            player = PlayerState(playing = true),
            settings = AppSettings(discord = DiscordSettings(enabled = true)),
            artwork = mapOf("cover" to Artwork("file:///private/cover.jpg")),
            publicAlbumArt = mapOf("album" to "https://coverartarchive.org/release/example/front-500"))
        assertEquals(state.publicAlbumArt["album"], discordArtworkUrl(state, song))
        assertFalse(discordActivity(state, 0).toString().contains("file:"))
        assertNull(discordArtworkUrl(state.copy(settings = state.settings.copy(discord =
            state.settings.discord.copy(hideDetails = true))), song))
        val custom = state.copy(settings = state.settings.copy(discord =
            state.settings.discord.copy(imageUrl = "https://images.example.com/{coverArt}/{albumId}")))
        assertEquals("https://images.example.com/cover/album", discordArtworkUrl(custom, song))
        assertNull(discordArtworkUrl(custom.copy(settings = custom.settings.copy(discord =
            custom.settings.discord.copy(hideDetails = true))), song))
    }

    @org.junit.Test(timeout = 10_000)
    fun discordIpcHandshakeActivityPingAndClear() {
        val directory = Files.createTempDirectory(File("build/tmp").also { it.mkdirs() }.toPath(), "ipc").toAbsolutePath()
        val socket = directory.resolve("discord-ipc-0")
        val executor = Executors.newSingleThreadExecutor()
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket))
            val worker = executor.submit {
                server.accept().use { client ->
                    val (opcode, handshake) = readFrame(client)
                    assertEquals(0, opcode)
                    assertEquals("123456789012345678", handshake["client_id"]?.jsonPrimitive?.content)
                    writeFrame(client, 1, buildJsonObject { put("evt", "READY") })
                    val (_, activity) = readFrame(client)
                    assertEquals("SET_ACTIVITY", activity["cmd"]?.jsonPrimitive?.content)
                    assertEquals("Track", activity["args"]?.jsonObject?.get("activity")?.jsonObject?.get("details")?.jsonPrimitive?.content)
                    writeFrame(client, 3, buildJsonObject { put("ping", true) })
                    assertEquals(4, readFrame(client).first)
                    writeFrame(client, 1, buildJsonObject { put("nonce", activity["nonce"]!!) })
                    val (_, clear) = readFrame(client)
                    assertEquals(JsonNull, clear["args"]?.jsonObject?.get("activity"))
                    writeFrame(client, 1, buildJsonObject { put("nonce", clear["nonce"]!!) })
                }
            }
            try {
                SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                    channel.connect(UnixDomainSocketAddress.of(socket))
                    DiscordIpc(channel).use { ipc ->
                        ipc.handshake("123456789012345678")
                        ipc.setActivity(buildJsonObject { put("details", "Track") })
                        ipc.setActivity(null)
                    }
                }
                worker.get(5, TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
                Files.deleteIfExists(socket)
                Files.deleteIfExists(directory)
            }
        }
    }

    @Test
    fun mprisExportsMetadataAndControlsPlaybackAndVolume(): Unit = runBlocking {
        assumeTrue("A session D-Bus is required; run via dbus-run-session.", System.getenv("DBUS_SESSION_BUS_ADDRESS") != null)
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val player = TestPlayer()
        val repository = TestRepository(song)
        val controller = MusicController(repository, player, scope)
        val name = "org.mpris.MediaPlayer2.grieg.test${ProcessHandle.current().pid()}"
        val mpris = Mpris(controller, scope, {}, {}, name)
        val bus = DBusConnectionBuilder.forSessionBus().withShared(false).build()
        try {
            withTimeout(5000) { controller.state.first { it.ready } }
            withTimeout(5000) { controller.state.first { it.artwork.containsKey("cover") } }
            withContext(dispatcher) { controller.playAll(listOf(song, song)) }
            withTimeout(5000) { controller.state.first { it.queue.current != null } }
            mpris.start()
            assertTrue(controller.state.value.mprisStatus.startsWith("Connected"), controller.state.value.mprisStatus)
            val remote = bus.getRemoteObject(name, "/org/mpris/MediaPlayer2", MprisPlayer::class.java)
            val props = bus.getRemoteObject(name, "/org/mpris/MediaPlayer2", Properties::class.java)
            val values = props.GetAll("org.mpris.MediaPlayer2.Player")
            assertEquals("Playing", values["PlaybackStatus"]?.value)
            val metadata = values["Metadata"]?.value as Map<*, *>
            assertTrue(metadata.containsKey("xesam:title"))
            assertEquals("file:///local-cover.png", (metadata["mpris:artUrl"] as org.freedesktop.dbus.types.Variant<*>).value)
            // Widgets/playerctl query Metadata directly, not only via GetAll. Preserve a{sv}.
            val directMetadata = props.Get<Map<String, Any>>(
                "org.mpris.MediaPlayer2.Player", "Metadata")
            assertEquals("file:///local-cover.png", directMetadata["mpris:artUrl"])
            props.Set("org.mpris.MediaPlayer2.Player", "Volume", .25)
            withTimeout(5000) { controller.state.first { it.settings.volume == .25f } }
            assertEquals(.25, props.Get<Double>("org.mpris.MediaPlayer2.Player", "Volume"))
            remote.Pause()
            withTimeout(5000) { controller.state.first { !it.player.playing } }
            remote.Play()
            withTimeout(5000) { controller.state.first { it.player.playing } }
            remote.Seek(10_000_000)
            withTimeout(5000) { controller.state.first { it.player.positionMs == 10_000L } }
            val track = (props.GetAll("org.mpris.MediaPlayer2.Player")["Metadata"]!!.value as Map<*, *>)["mpris:trackid"]
                as org.freedesktop.dbus.types.Variant<*>
            remote.SetPosition(track.value as DBusPath, 40_000_000)
            withTimeout(5000) { controller.state.first { it.player.positionMs == 40_000L } }
            val oldKey = controller.state.value.queue.current?.key
            remote.Next()
            withTimeout(5000) { controller.state.first { it.queue.current?.key != oldKey } }
            remote.Stop()
            withTimeout(5000) { controller.state.first { it.queue.current == null } }
            assertEquals("Stopped", props.Get<String>("org.mpris.MediaPlayer2.Player", "PlaybackStatus"))
            assertTrue(props.Get<Map<String, Any>>(
                "org.mpris.MediaPlayer2.Player", "Metadata").isEmpty())
        } finally {
            mpris.close()
            bus.close()
            scope.cancel()
            dispatcher.close()
        }
    }

    private fun readFrame(channel: SocketChannel): Pair<Int, JsonObject> {
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        while (header.hasRemaining()) check(channel.read(header) >= 0)
        header.flip()
        val opcode = header.int
        val body = ByteBuffer.allocate(header.int)
        while (body.hasRemaining()) check(channel.read(body) >= 0)
        return opcode to Json.parseToJsonElement(String(body.array(), Charsets.UTF_8)).jsonObject
    }
    private fun writeFrame(channel: SocketChannel, opcode: Int, json: JsonObject) {
        val bytes = json.toString().toByteArray()
        val buffer = ByteBuffer.allocate(8 + bytes.size).order(ByteOrder.LITTLE_ENDIAN).putInt(opcode).putInt(bytes.size).put(bytes).flip()
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    private class TestPlayer : LocalPlayer {
        override val state = MutableStateFlow(PlayerState())
        override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {
            state.value = PlayerState(playing = play, positionMs = positionMs, durationMs = song.duration * 1000L)
        }
        override fun play() { state.value = state.value.copy(playing = true) }
        override fun pause() { state.value = state.value.copy(playing = false) }
        override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(volume: Float) {}
        override fun stop() { state.value = PlayerState() }
        override fun close() {}
    }
    private class TestRepository(private val song: Song) : MusicRepository {
        override suspend fun restore() = LibrarySnapshot(songs = listOf(song), downloaded = setOf(song.id),
            account = ServerAccount("https://example.com", "user", "token", "salt"))
        // Exercise the single-slash URI produced by older artwork caches.
        override suspend fun artwork(coverArt: String) = Artwork("file:/local-cover.png")
        override suspend fun connect(url: String, username: String, password: String) = restore()
        override suspend fun refresh() = listOf(song)
        override suspend fun refreshPlaylists() = PlaylistCatalog(emptyList(), listOf(song))
        override suspend fun saveLocalPlaylist(playlist: Playlist) {}
        override suspend fun deleteLocalPlaylist(id: String) {}
        override suspend fun saveSettings(settings: AppSettings) {}
        override suspend fun download(song: Song, progress: (Long, Long) -> Unit) {}
        override suspend fun deleteDownload(song: Song) {}
        override fun localPath(song: Song) = "/local.flac"
        override suspend fun saveQueue(queue: PlaybackQueue) {}
        override suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue) {}
        override suspend fun flushScrobbles() = 0
        override suspend fun pendingScrobbles() = 0
        override fun now() = System.currentTimeMillis()
    }
}
