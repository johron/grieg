package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.util.UUID
import kotlin.math.abs

/** Local Discord IPC; optional public artwork uploads. No Discord user token. */
class DiscordPresence(
    private val controller: MusicController, scope: CoroutineScope,
    private val allowArtworkUploads: Boolean = false
) {
    private val job = scope.launch(Dispatchers.IO) {
        var session: DiscordIpc? = null
        var clientId: String? = null
        var lastState: MusicState? = null
        var lastSent = 0L
        var nextConnect = 0L
        val covers = mutableMapOf<Pair<Any?, String>, Pair<String?, Long>>()
        var lastArtwork: String? = null
        try {
            while (isActive) {
                val state = controller.state.value
                val prefs = state.settings.discord
                val now = System.currentTimeMillis()
                val song = state.songs.find { it.id == state.queue.current?.songId }
                var uploaded: String? = null
                if (allowArtworkUploads && prefs.enabled && !prefs.hideDetails &&
                    prefs.applicationId.matches(Regex("[0-9]{15,22}")) &&
                    (state.player.playing || prefs.showWhenPaused) && song != null &&
                    discordArtworkUrl(state, song) == null
                ) {
                    val uri = state.artwork[song.coverArt]?.localUri
                    if (uri != null) {
                        val key = state.account to uri
                        covers.entries.removeAll { it.value.second <= now }
                        val cached = covers[key]
                        if (cached != null) {
                            uploaded = cached.first
                        } else {
                            uploaded = try {
                                uploadDiscordArtwork(uri)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                println("[Artwork] Upload failed: ${e::class.simpleName}")
                                null
                            }
                            covers[key] = uploaded to (System.currentTimeMillis() +
                                    if (uploaded != null) 150 * 60_000L else 60_000L)
                        }
                    }
                }
                val latest = controller.state.value
                if (latest.account != state.account || latest.settings.discord != prefs ||
                    latest.queue.current != state.queue.current
                ) {
                    delay(100)
                    continue
                }
                val activity = discordActivity(latest, System.currentTimeMillis(), uploaded)
                try {
                    if (!prefs.enabled || prefs.applicationId != clientId || activity == null) {
                        if (session != null) {
                            withTimeout(3000) { runInterruptible { session!!.setActivity(null) } }
                            session.close()
                            session = null
                        }
                        lastState = null
                    }
                    if (!prefs.enabled) {
                        controller.reportIntegrations(discord = "Disabled")
                    } else if (!prefs.applicationId.matches(Regex("[0-9]{15,22}"))) {
                        controller.reportIntegrations(discord = "Enter a Discord application ID")
                    } else if (activity == null) {
                        controller.reportIntegrations(discord = "Idle · nothing shared")
                    } else {
                        if (session == null && now >= nextConnect) {
                            nextConnect = now + 15_000
                            session = withTimeout(5000) { runInterruptible { DiscordIpc.connect(prefs.applicationId) } }
                            clientId = prefs.applicationId
                            lastState = null
                        }
                        val old = lastState
                        val seeked = old != null && abs(
                            state.player.positionMs - old.player.positionMs -
                                    if (old.player.playing) now - lastSent else 0
                        ) > 3000
                        val changed = old == null || old.queue.current != state.queue.current ||
                                old.settings.discord != prefs || old.player.playing != state.player.playing ||
                                old.publicAlbumArt != state.publicAlbumArt || lastArtwork != uploaded || seeked || now - lastSent >= 15_000
                        if (session != null && changed && (old == null || now - lastSent >= 5000)) {
                            withTimeout(5000) { runInterruptible { session!!.setActivity(activity) } }
                            lastArtwork = uploaded
                            lastState = latest
                            lastSent = now
                            controller.reportIntegrations(discord = "Connected")
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    session?.close()
                    session = null
                    lastState = null
                    nextConnect = now + 15_000
                    controller.reportIntegrations(discord = "Waiting for Discord · ${e.message ?: "connection unavailable"}")
                }
                delay(1000)
            }
        } finally {
            session?.close()
        }
    }

    suspend fun close() {
        job.cancelAndJoin()
    }
}

internal fun discordActivity(
    state: MusicState,
    nowMs: Long,
    uploadedArtwork: String? = null
): JsonObject? {
    val prefs = state.settings.discord

    if (!prefs.enabled ||
        (!state.player.playing && !prefs.showWhenPaused)
    ) return null

    val song = state.songs.find {
        it.id == state.queue.current?.songId
    } ?: return null

    return buildJsonObject {
        put("type", 2) // Listening
        put("name", if (prefs.hideDetails) "Grieg" else song.artist.take(128))

        put(
            "status_display_type",
            if (prefs.hideDetails) 0 else 1
        )

        if (prefs.hideDetails) {
            put("details", "Local music")
        } else {
            put("details", song.title.take(128))
            put("state", song.artist.take(128))
        }

        if (prefs.showProgress &&
            state.player.playing &&
            !prefs.hideDetails
        ) {
            val start = nowMs - state.player.positionMs
            val duration = state.player.durationMs
                .takeIf { it > 0 }
                ?: (song.duration * 1000L)

            putJsonObject("timestamps") {
                put("start", start)
                if (duration > 0) {
                    put("end", start + duration)
                }
            }
        }

        val image = discordArtworkUrl(state, song)
            ?: uploadedArtwork.takeUnless { prefs.hideDetails }
        putJsonObject("assets") {
            image?.let { put("large_image", it) }
            if (!prefs.hideDetails && prefs.showAlbum && song.album.isNotBlank()) {
                put("large_text", song.album.take(128))
            }
            put("small_image", "subsonic")
            put("small_text", "Powered by Subsonic and Grieg")
        }
    }
}

internal fun discordArtworkUrl(
    state: MusicState,
    song: Song
): String? {
    val prefs = state.settings.discord

    fun validUrl(value: String?): String? {
        return value?.trim()?.takeIf { url ->
            runCatching {
                val uri = URI(url)

                uri.scheme.equals("https", ignoreCase = true) &&
                        !uri.host.isNullOrBlank() &&
                        uri.userInfo == null
            }.getOrDefault(false)
        }
    }

    val template = prefs.imageUrl.trim()

    val custom = if (
        prefs.hideDetails && template.contains('{')
    ) {
        null
    } else {
        validUrl(
            template
                .replace(
                    "{coverArt}",
                    URLEncoder.encode(song.coverArt, "UTF-8")
                )
                .replace(
                    "{albumId}",
                    URLEncoder.encode(song.albumId, "UTF-8")
                )
        )
    }

    val public = if (!prefs.hideDetails) {
        validUrl(state.publicAlbumArt[song.albumId])
    } else {
        null
    }

    val artwork = custom ?: public

    return artwork
}

internal class DiscordIpc(private val channel: SocketChannel) : AutoCloseable {
    companion object {
        fun connect(applicationId: String): DiscordIpc {
            val runtime = System.getenv("XDG_RUNTIME_DIR")
            val roots = listOfNotNull(
                runtime,
                runtime?.let { "$it/app/com.discordapp.Discord" },
                runtime?.let { "$it/snap.discord" },
                System.getenv("TMPDIR"),
                System.getenv("TMP"),
                System.getenv("TEMP"),
                "/tmp"
            ).distinct()
            for (root in roots) for (index in 0..9) {
                val socket = File(root, "discord-ipc-$index")
                if (!socket.exists()) continue
                val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
                try {
                    channel.connect(UnixDomainSocketAddress.of(socket.toPath()))
                    val ipc = DiscordIpc(channel)
                    ipc.handshake(applicationId)
                    return ipc
                } catch (e: Exception) {
                    channel.close()
                    if (Thread.currentThread().isInterrupted) throw e
                }
            }
            throw IOException("desktop client not found")
        }
    }

    fun handshake(applicationId: String) {
        write(0, buildJsonObject { put("v", 1); put("client_id", applicationId) })
        val response = readMessage()
        check(response["evt"]?.jsonPrimitive?.content == "READY") { "Discord rejected the application ID." }
    }

    fun setActivity(activity: JsonObject?) {
        val nonce = UUID.randomUUID().toString()
        write(1, buildJsonObject {
            put("cmd", "SET_ACTIVITY")
            putJsonObject("args") {
                put("pid", ProcessHandle.current().pid())
                put("activity", activity ?: JsonNull)
            }
            put("nonce", nonce)
        })
        while (true) {
            val reply = readMessage()
            if (reply["nonce"]?.jsonPrimitive?.contentOrNull != nonce) continue
            if (reply["evt"]?.jsonPrimitive?.contentOrNull == "ERROR") {
                throw IOException(
                    reply["data"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: "Discord rejected presence."
                )
            }
            return
        }
    }

    private fun write(opcode: Int, value: JsonObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        val frame = ByteBuffer.allocate(bytes.size + 8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(opcode).putInt(bytes.size).put(bytes).flip()
        while (frame.hasRemaining()) channel.write(frame)
    }

    private fun readMessage(): JsonObject {
        while (true) {
            val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            readFully(header)
            header.flip()
            val opcode = header.int
            val length = header.int
            check(length in 0..1_048_576) { "Invalid Discord IPC frame." }
            val body = ByteBuffer.allocate(length)
            readFully(body)
            val message = Json.parseToJsonElement(String(body.array(), Charsets.UTF_8)).jsonObject
            when (opcode) {
                1 -> return message
                2 -> throw IOException("Discord closed the connection.")
                3 -> write(4, message)
                4 -> Unit
                else -> throw IOException("Unsupported Discord IPC frame.")
            }
        }
    }

    private fun readFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) if (channel.read(buffer) < 0) throw EOFException("Discord disconnected.")
    }

    override fun close() {
        runCatching { channel.close() }
    }
}
