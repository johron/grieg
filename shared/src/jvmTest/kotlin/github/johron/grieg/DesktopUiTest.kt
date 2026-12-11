package github.johron.grieg

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult

@OptIn(ExperimentalTestApi::class)
class DesktopUiTest {
    @Test
    fun artworkLoaderDecodesCachedCoverFile(): Unit = runBlocking {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val file = Files.createTempFile("grieg-art", ".image").toFile()
        val image = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        javax.imageio.ImageIO.write(image, "png", file)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).build()
        try {
            val result = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(file.toURI().toASCIIString()).size(46).build())
            assertIs<SuccessResult>(result)
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    @Test
    fun paletteCanOpenSearchCloseAndReopenWithoutFocusCrash() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1120, height = 800) {
            val root = Files.createTempDirectory("grieg-ui").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(SubsonicRepository(root), SilentPlayer(), scope)
            var show by mutableStateOf(false)
            try {
                setContent {
                    Button(onClick = { show = true }) { Text("Open commands") }
                    if (show) CommandPalette(MusicState(), controller, { show = false }, {}, {})
                }
                repeat(3) {
                    onNodeWithText("Open commands").performClick()
                    onNodeWithText("Commands, tracks, playlists…").performTextInput("volume")
                    onNodeWithText("Volume up").performClick()
                    onNodeWithText("Volume down").assertDoesNotExist()
                }
                waitForIdle()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun playbackIsCenteredAtDesktopWidths() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1600, height = 800) {
            val root = Files.createTempDirectory("grieg-ui").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(SubsonicRepository(root), SilentPlayer(), scope)
            val song = Song("one", "A long track title", "Artist", "Album", 180, "flac")
            val state = MusicState(songs = listOf(song), queue = PlaybackQueue(QueueEntry("one", song.id)))
            try {
                setContent { NowPlaying(state, controller) }
                val play = onNodeWithContentDescription("Play", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val progress = onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot
                assertEquals(800f, play.center.x, 2f)
                assertEquals(800f, progress.center.x, 2f)
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    private class SilentPlayer : LocalPlayer {
        override val state = MutableStateFlow(PlayerState())
        override fun load(path: String, song: Song, positionMs: Long, play: Boolean) {}
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMs: Long) {}
        override fun setVolume(volume: Float) {}
        override fun stop() {}
        override fun close() {}
    }
}
