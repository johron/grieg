package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*

class DesktopPlaybackTest {
    @Test
    fun engineOptionsDisableConfigurationAndVideo() {
        val options = desktopMpvOptions().toMap()
        assertEquals("no", options["config"])
        assertEquals("no", options["load-scripts"])
        assertEquals("no", options["video"])
        assertEquals("no", options["audio-display"])
    }

    @Test
    fun repeatedPlayDuringOpeningAndPlaybackDoesNotRestartMpv(): Unit = runBlocking {
        assumeTrue("Requires libmpv.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = silentWav(10)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val trace = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val player = withContext(Dispatchers.Swing) { DesktopLocalPlayer(scope) { trace.add(it) } }
        val song = Song("silence", "Silence", "Test", "Test", 10, "wav")
        try {
            withContext(Dispatchers.Swing) {
                player.load(file.path, song, 0, true)
                repeat(5) { player.play() } // Before mpv finishes opening the file.
            }
            withTimeout(5000) { player.state.first { it.positionMs >= 750 || it.error != null } }
            assertNull(player.state.value.error)
            val before = player.state.value.positionMs
            repeat(4) {
                withContext(Dispatchers.Swing) { player.play() }
                delay(200)
            }
            assertTrue(player.state.value.positionMs >= before)
            withContext(Dispatchers.Swing) { player.pause() }
            assertFalse(player.state.value.playing)
            delay(250)
            val pausedAt = player.state.value.positionMs
            withContext(Dispatchers.Swing) { player.play() }
            delay(600)
            assertTrue(player.state.value.playing)
            assertTrue(player.state.value.positionMs >= pausedAt)
            assertEquals(1, trace.count { it.startsWith("native start ") }, trace.joinToString("\n"))
            assertFalse(trace.any { it.startsWith("command seek ") }, trace.joinToString("\n"))
        } finally {
            withContext(Dispatchers.Swing) { player.close() }
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun nativeTrackStartupDoesNotRewindOrBrieflyPause(): Unit = runBlocking {
        assumeTrue("Requires libmpv and desktop runtime libraries.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = silentWav(6)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val player = withContext(Dispatchers.Swing) { DesktopLocalPlayer(scope) }
        val song = Song("silence", "Silence", "Test", "Test", 6, "wav")
        try {
            // Cover both a new track and restoring a paused track at a saved position.
            for (start in listOf(0L, 1500L)) {
                withContext(Dispatchers.Swing) { player.load(file.path, song, start, false) }
                delay(300)
                assertFalse(player.state.value.playing)
                assertEquals(start, player.state.value.positionMs)
                val samples = java.util.Collections.synchronizedList(mutableListOf<PlayerState>())
                val observer = scope.launch { player.state.collect { samples += it } }
                try {
                    withContext(Dispatchers.Swing) { player.play() }
                    withTimeout(5000) { player.state.first { it.playing || it.error != null } }
                    delay(1800)
                    val sequence = synchronized(samples) { samples.toList() }.dropWhile { !it.playing }
                    assertTrue(sequence.size >= 3, "Need several native playback samples")
                    assertTrue(sequence.all { it.error == null && it.playing }, "Unexpected pause: $sequence")
                    assertTrue(sequence.first().positionMs >= start - 100, "Resume started from the intro: $sequence")
                    assertTrue(sequence.zipWithNext().all { (a, b) -> b.positionMs >= a.positionMs - 50 },
                        "Playback rewound during startup: $sequence")
                    assertTrue(sequence.last().positionMs > start + 500, "Playback did not advance: $sequence")
                } finally {
                    observer.cancelAndJoin()
                    withContext(Dispatchers.Swing) { player.stop() }
                }
            }
        } finally {
            withContext(Dispatchers.Swing) { player.close() }
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun nativePlayerHandlesTrackChangesAndRepeatedClose(): Unit = runBlocking {
        assumeTrue("Requires libmpv and desktop runtime libraries.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = silentWav(3)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val player = withContext(Dispatchers.Swing) { DesktopLocalPlayer(scope) }
        val song = Song("silence", "Silence", "Test", "Test", 3, "wav")
        try {
            withContext(Dispatchers.Swing) { player.load(file.path, song, 500, false) }
            delay(400)
            assertFalse(player.state.value.playing)
            assertEquals(500L, player.state.value.positionMs)
            withContext(Dispatchers.Swing) { player.play() }
            withTimeout(5000) { player.state.first { it.playing || it.error != null } }
            assertNull(player.state.value.error)
            repeat(8) {
                withContext(Dispatchers.Swing) {
                    player.load(file.path, song, 0, true)
                    player.seek(1000)
                    player.pause()
                    player.stop()
                }
                delay(30)
            }
            withContext(Dispatchers.Swing) {
                player.load(file.path, song, 0, true)
                player.close()
                player.close()
                player.play()
            }
            delay(400) // Queued native callbacks must not use released handles.
        } finally {
            withContext(Dispatchers.Swing) { player.close() }
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun nativePlayerSeeksDuringOpeningReportsEofAndReportsMissingFiles(): Unit = runBlocking {
        assumeTrue("Requires libmpv.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = silentWav(3)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val player = withContext(Dispatchers.Swing) { DesktopLocalPlayer(scope) }
        val song = Song("silence", "Silence", "Test", "Test", 3, "wav")
        try {
            withContext(Dispatchers.Swing) {
                player.setVolume(0.25f)
                player.load(file.path, song, 0, false)
                player.seek(1750)
            }
            delay(400)
            assertNull(player.state.value.error)
            assertFalse(player.state.value.playing)
            assertTrue(kotlin.math.abs(player.state.value.positionMs - 1750) < 25, "${player.state.value}")
            withContext(Dispatchers.Swing) { player.play() }
            val ended = withTimeout(5000) { player.state.first { it.ended || it.error != null } }
            assertNull(ended.error)
            assertTrue(ended.ended)
            assertFalse(ended.playing)
            withContext(Dispatchers.Swing) { player.load(file.path + ".missing", song, 0, true) }
            val failed = withTimeout(5000) { player.state.first { it.error != null } }
            assertFalse(failed.playing)
            assertFalse(failed.ended)
            withContext(Dispatchers.Swing) { player.stop() }
            delay(250)
            assertEquals(PlayerState(), player.state.value)
        } finally {
            withContext(Dispatchers.Swing) { player.close() }
            scope.cancel()
            file.delete()
        }
    }

    private fun silentWav(seconds: Int): java.io.File {
        val file = Files.createTempFile("grieg-silence", ".wav").toFile()
        val pcm = ByteArray(44_100 * 2 * seconds)
        file.writeBytes(ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(44_100).putInt(88_200)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size).put(pcm).array())
        return file
    }
}
