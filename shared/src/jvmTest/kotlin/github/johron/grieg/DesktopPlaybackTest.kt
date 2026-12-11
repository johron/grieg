package github.johron.grieg

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*

class DesktopPlaybackTest {
    @Test
    fun nativePlayerHandlesTrackChangesAndRepeatedClose(): Unit = runBlocking {
        assumeTrue("Requires libVLC and desktop runtime libraries.", System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = Files.createTempFile("grieg-silence", ".wav").toFile()
        val pcm = ByteArray(44_100 * 2 * 3)
        val wave = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(44_100).putInt(88_200)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size).put(pcm).array()
        file.writeBytes(wave)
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
}
