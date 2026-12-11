package github.johron.grieg

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.awt.ComposeWindow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult

@OptIn(ExperimentalTestApi::class)
class DesktopUiTest {
    @Test
    fun listScrollbarIsVisibleAndMouseDraggable() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 500) {
            val state = LazyListState()
            setContent {
                ScrollList(Modifier.fillMaxSize(), state = state) {
                    items(200) { index -> Text("Track $index", Modifier.height(48.dp)) }
                }
            }
            val bar = onNodeWithContentDescription("Vertical scrollbar")
            bar.assertExists()
            bar.performMouseInput {
                moveTo(Offset(center.x, 12f))
                press()
                advanceEventTime(500)
                moveTo(Offset(center.x, height * .8f))
                release()
            }
            waitForIdle()
            assertTrue(state.firstVisibleItemIndex > 0, "Dragging the scrollbar should move the list")
            bar.assertExists()
        }
    }

    @Test
    fun shortListDoesNotShowAnUnnecessaryScrollbar() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 500) {
            setContent {
                ScrollList(Modifier.fillMaxSize()) {
                    item { Text("One track") }
                }
            }
            onNodeWithContentDescription("Vertical scrollbar").assertDoesNotExist()
        }
    }

    @Test
    fun nativeWindowContentTracksResize(): Unit = runBlocking {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        val measured = java.util.concurrent.atomic.AtomicReference(IntSize.Zero)
        val window = withContext(Dispatchers.Swing) {
            ComposeWindow().apply {
                setSize(700, 500)
                setContent {
                    Box(Modifier.fillMaxSize().background(Color.Green).onSizeChanged { measured.set(it) })
                }
                isVisible = true
            }
        }
        try {
            withTimeout(5000) { while (measured.get().width == 0) delay(30) }
            val original = measured.get()
            withContext(Dispatchers.Swing) { window.setSize(1000, 700) }
            withTimeout(5000) {
                while (measured.get().width <= original.width || measured.get().height <= original.height) delay(30)
            }
            withTimeout(5000) {
                while (measured.get() != withContext(Dispatchers.Swing) {
                    IntSize(window.contentPane.width, window.contentPane.height)
                }) delay(30)
            }
            withContext(Dispatchers.Swing) { window.setSize(700, 500) }
            // A tiling compositor may replace the requested size. Match its actual
            // content bounds rather than asserting that the WM accepted 700x500.
            delay(300)
            withTimeout(5000) {
                while (true) {
                    val content = withContext(Dispatchers.Swing) {
                        IntSize(window.contentPane.width, window.contentPane.height)
                    }
                    if (measured.get() == content) break
                    delay(30)
                }
            }
        } finally {
            withContext(Dispatchers.Swing) { window.dispose() }
        }
    }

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
