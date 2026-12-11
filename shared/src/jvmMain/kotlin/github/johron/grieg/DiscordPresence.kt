package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.util.UUID
import kotlin.math.abs

/** Local Discord IPC only. No Discord user token, gateway connection, or cover upload. */
class DiscordPresence(private val controller: MusicController, scope: CoroutineScope) {
    private val job = scope.launch(Dispatchers.IO) {
        var session: DiscordIpc? = null
        var clientId: String? = null
        var lastState: MusicState? = null
        var lastSent = 0L
        var nextConnect = 0L
        try {
            while (isActive) {
                val state = controller.state.value
                val prefs = state.settings.discord
                val now = System.currentTimeMillis()
                val activity = discordActivity(state, now)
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
                        val seeked = old != null && abs(state.player.positionMs - old.player.positionMs -
                            if (old.player.playing) now - lastSent else 0) > 3000
                        val changed = old == null || old.queue.current != state.queue.current ||
                            old.settings.discord != prefs || old.player.playing != state.player.playing || seeked
                        if (session != null && changed && (old == null || now - lastSent >= 5000)) {
                            withTimeout(5000) { runInterruptible { session!!.setActivity(activity) } }
                            lastState = state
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

    suspend fun close() { job.cancelAndJoin() }
}

internal fun discordActivity(state: MusicState, nowMs: Long): JsonObject? {
    val prefs = state.settings.discord
    if (!prefs.enabled || (!state.player.playing && !prefs.showWhenPaused)) return null
    val song = state.songs.find { it.id == state.queue.current?.songId } ?: return null
    return buildJsonObject {
        put("type", 2) // Listening
        put("name", "Grieg")
        put("status_display_type", if (prefs.hideDetails) 0 else when (prefs.displayLine) { "track" -> 2; "artist" -> 1; else -> 0 })
        put("details", (if (prefs.hideDetails) "Local music" else
            (if (state.player.playing) "" else "Paused · ") + song.title).take(128))
        if (!prefs.hideDetails) put("state", (song.artist + if (prefs.showAlbum) " · ${song.album}" else "").take(128))
        if (prefs.showProgress && state.player.playing && !prefs.hideDetails) {
            val start = nowMs - state.player.positionMs
            val duration = state.player.durationMs.takeIf { it > 0 } ?: song.duration * 1000L
            putJsonObject("timestamps") {
                put("start", start)
                if (duration > state.player.positionMs) put("end", start + duration)
            }
        }
        if (prefs.imageUrl.startsWith("https://")) putJsonObject("assets") {
            put("large_image", prefs.imageUrl)
            put("large_text", if (!prefs.hideDetails && prefs.showAlbum) song.album.take(128) else "Grieg")
        }
        if (prefs.buttonLabel.isNotBlank() && prefs.buttonUrl.startsWith("https://")) putJsonArray("buttons") {
            add(buildJsonObject { put("label", prefs.buttonLabel.take(32)); put("url", prefs.buttonUrl) })
        }
    }
}

internal class DiscordIpc(private val channel: SocketChannel) : AutoCloseable {
    companion object {
        fun connect(applicationId: String): DiscordIpc {
            val runtime = System.getenv("XDG_RUNTIME_DIR")
            val roots = listOfNotNull(runtime, runtime?.let { "$it/app/com.discordapp.Discord" },
                runtime?.let { "$it/snap.discord" }, System.getenv("TMPDIR"), System.getenv("TMP"), System.getenv("TEMP"), "/tmp").distinct()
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
                throw IOException(reply["data"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "Discord rejected presence.")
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
    override fun close() { runCatching { channel.close() } }
}
