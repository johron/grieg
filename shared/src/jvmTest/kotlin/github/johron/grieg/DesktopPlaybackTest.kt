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
import uk.co.caprica.vlcj.player.base.State

class DesktopPlaybackTest {
    @Test
    fun bufferingDoesNotReportAPauseButRealPausesAndErrorsDo() {
        val playing = PlayerState(playing = true)
        assertTrue(desktopReportsPlaying(true, State.OPENING, playing))
        assertTrue(desktopReportsPlaying(true, State.BUFFERING, playing))
        assertTrue(desktopReportsPlaying(true, State.PLAYING, playing))
        assertFalse(desktopReportsPlaying(true, State.PAUSED, playing))
        assertFalse(desktopReportsPlaying(false, State.PLAYING, playing))
        assertFalse(desktopReportsPlaying(true, State.ENDED, playing))
        assertFalse(desktopReportsPlaying(true, State.ERROR, playing))
    }

    @Test
    fun repeatedPlayDuringOpeningAndPlaybackDoesNotRestartVlc(): Unit = runBlocking {
        assumeTrue("Requires libVLC.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = silentWav(10)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val trace = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val player = withContext(Dispatchers.Swing) { DesktopLocalPlayer(scope) { trace.add(it) } }
        val song = Song("silence", "Silence", "Test", "Test", 10, "wav")
        try {
            withContext(Dispatchers.Swing) {
                player.load(file.path, song, 0, true)
                repeat(5) { player.play() } // Before VLC can dispatch its first Playing event.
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
    fun startOptionsOnlySpecifyAResumePositionWhenNeeded() {
        assertContentEquals(arrayOf(":no-video", ":no-spu"), desktopMediaOptions(0))
        assertContentEquals(arrayOf(":no-video", ":no-spu"), desktopMediaOptions(-100))
        assertContentEquals(arrayOf(":no-video", ":no-spu", ":start-time=1.5"), desktopMediaOptions(1500))
    }

    @Test
    fun nativeTrackStartupDoesNotRewindOrBrieflyPause(): Unit = runBlocking {
        assumeTrue("Requires libVLC and desktop runtime libraries.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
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
        assumeTrue("Requires libVLC and desktop runtime libraries.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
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
