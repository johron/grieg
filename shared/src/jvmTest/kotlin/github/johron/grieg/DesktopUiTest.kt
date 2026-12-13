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
    fun startupDoesNotShowLoginWhileRestoringSavedSession() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1000, height = 700) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val gate = CompletableDeferred<Unit>()
            val repository = QueueUiRepository(LibrarySnapshot(
                account = ServerAccount("https://music.example", "listener", "token", "salt"),
            ), gate)
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent { App(controller) }
                onNodeWithText("Server URL").assertDoesNotExist()
                onNodeWithText("Connect").assertDoesNotExist()
                gate.complete(Unit)
                waitUntil { controller.state.value.ready }
                onNodeWithText("Your library").assertIsDisplayed()
                onNodeWithText("Server URL").assertDoesNotExist()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun firstLaunchShowsLoginOnlyAfterLocalRestoreCompletes() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 360, height = 720) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val gate = CompletableDeferred<Unit>()
            val controller = MusicController(QueueUiRepository(LibrarySnapshot(), gate), SilentPlayer(), scope)
            try {
                setContent { App(controller) }
                onNodeWithText("Server URL").assertDoesNotExist()
                gate.complete(Unit)
                waitUntil { controller.state.value.ready }
                onNodeWithText("Server URL").assertIsDisplayed()
                onNodeWithText("Connect").assertIsDisplayed()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun mobileNavigationStaysBelowPlaybackAndSwitchesPages() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 360, height = 720) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val song = Song("a", "Mobile track", "Artist", "Album", 90, "flac")
            val repository = QueueUiRepository(LibrarySnapshot(
                account = ServerAccount("https://music.example", "listener", "token", "salt"),
                songs = listOf(song), downloaded = setOf(song.id),
                queue = PlaybackQueue(QueueEntry("current", song.id)),
            ))
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent { App(controller) }
                waitUntil { controller.state.value.ready }
                onNodeWithText("Your library").assertIsDisplayed()
                val playback = onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot
                val library = onNodeWithText("Library").fetchSemanticsNode().boundsInRoot
                assertTrue(library.top > playback.bottom, "Mobile navigation belongs below the mini player")
                onNodeWithText("Play all").assertIsDisplayed()
                onNodeWithText("Queue").performClick()
                onNodeWithText("Now playing").assertIsDisplayed()
                onNodeWithText("Your library").assertDoesNotExist()
                onNodeWithText("Playlists").performClick()
                onNodeWithText("New playlist").assertIsDisplayed()
                onNodeWithText("Library").performClick()
                onNodeWithText("Your library").assertIsDisplayed()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun librarySearchCanBeCleared() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1000, height = 700) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val song = Song("a", "Searchable track", "Artist", "Album", 90, "flac")
            val controller = MusicController(QueueUiRepository(LibrarySnapshot(
                account = ServerAccount("https://music.example", "listener", "token", "salt"),
                songs = listOf(song), downloaded = setOf(song.id),
            )), SilentPlayer(), scope)
            try {
                setContent { App(controller) }
                waitUntil { controller.state.value.ready }
                onNodeWithContentDescription("Clear search").assertDoesNotExist()
                onNode(hasSetTextAction()).performTextInput("no matching track")
                onNodeWithText("Nothing here matches.").assertIsDisplayed()
                onNodeWithContentDescription("Clear search").performClick()
                onNodeWithContentDescription("Clear search").assertDoesNotExist()
                onNodeWithText("Searchable track").assertIsDisplayed()
                onNodeWithText("Find a track, artist or album").assertIsDisplayed()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun songTableStartsAtTopAndResetsForNewPagesAndSorting() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1000, height = 600) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(QueueUiRepository(LibrarySnapshot()), SilentPlayer(), scope)
            val songs = (0..99).map {
                Song("$it", "Track ${it.toString().padStart(3, '0')}", "Artist", "Album", 90, "flac",
                    addedAt = it + 1L)
            }
            var page by mutableStateOf(0)
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    SongTable(songs, state, controller, Modifier.fillMaxSize(), resetKey = page) { _, _ -> }
                }
                onNodeWithText("Track 099").assertIsDisplayed()
                val initialTop = onNodeWithText("Track 099").fetchSemanticsNode().boundsInRoot.top
                onNode(hasScrollToIndexAction()).performScrollToIndex(40)
                onNodeWithText("Track 099").assertDoesNotExist()
                runOnIdle { page++ }
                onNodeWithText("Track 099").assertIsDisplayed()
                assertEquals(initialTop, onNodeWithText("Track 099").fetchSemanticsNode().boundsInRoot.top)
                onNode(hasScrollToIndexAction()).performScrollToIndex(40)
                onNodeWithContentDescription("Sort by Title, not sorted").performClick()
                onNodeWithText("Track 000").assertIsDisplayed()
                assertEquals(initialTop, onNodeWithText("Track 000").fetchSemanticsNode().boundsInRoot.top)
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun songTableHeadersToggleSortOrder() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 1000, height = 600) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(QueueUiRepository(LibrarySnapshot()), SilentPlayer(), scope)
            val songs = listOf(
                Song("a", "Short track", "Zulu", "Second", 90, "flac"),
                Song("b", "Long track", "Alpha", "First", 240, "flac"),
            )
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    SongTable(songs, state, controller, Modifier.fillMaxSize()) { _, _ -> }
                }
                onNodeWithContentDescription("Sort by Date added, descending").assertExists()
                onNodeWithContentDescription("Sort by Artist, not sorted").performClick()
                assertTrue(onNodeWithText("Long track").fetchSemanticsNode().boundsInRoot.top <
                    onNodeWithText("Short track").fetchSemanticsNode().boundsInRoot.top)
                assertTrue(onNodeWithText("1").fetchSemanticsNode().boundsInRoot.top <
                    onNodeWithText("2").fetchSemanticsNode().boundsInRoot.top)
                onNodeWithContentDescription("Sort by Artist, ascending").performClick()
                assertTrue(onNodeWithText("Short track").fetchSemanticsNode().boundsInRoot.top <
                    onNodeWithText("Long track").fetchSemanticsNode().boundsInRoot.top)
                onNodeWithContentDescription("Sort by Duration, not sorted").performClick()
                onNodeWithContentDescription("Sort by Duration, ascending").assertExists()
                onNodeWithContentDescription("Sort by Date added, not sorted").performClick()
                onNodeWithContentDescription("Sort by Date added, descending").assertExists()
                onNodeWithContentDescription("Sort by Date added, descending").performClick()
                onNodeWithContentDescription("Sort by Date added, ascending").assertExists()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun mobileTableOffersAllSortColumnsWithoutWideHeaders() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 360, height = 640) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(QueueUiRepository(LibrarySnapshot()), SilentPlayer(), scope)
            val song = Song("a", "Mobile track", "Artist", "Album", 90, "flac")
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    SongTable(listOf(song), state, controller, Modifier.fillMaxSize()) { _, _ -> }
                }
                onNodeWithText("Mobile track").assertIsDisplayed()
                onNodeWithContentDescription("Sort by Artist, not sorted").assertDoesNotExist()
                onNodeWithText("Sort: Date added ↓").performClick()
                onNodeWithText("Album").performClick()
                onNodeWithText("Sort: Album ↑").assertIsDisplayed()
                onNodeWithText("Sort: Album ↑").performClick()
                onNodeWithText("Date added").performClick()
                onNodeWithText("Sort: Date added ↓").assertIsDisplayed()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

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
    fun queueStartsNearCurrentTrackAndKeepsOlderHistoryScrollable() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val root = Files.createTempDirectory("grieg-queue-scroll-ui").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(SubsonicRepository(root), SilentPlayer(), scope)
            val songs = (1..30).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val listState = LazyListState()
            var state by mutableStateOf(MusicState(songs = songs, queue = PlaybackQueue(
                current = QueueEntry("current", "9"),
                upcoming = (10..30).map { QueueEntry("next-$it", "$it") },
                history = (1..8).map { QueueEntry("history-$it", "$it") },
            )))
            try {
                setContent { Queue(state, controller, Modifier.fillMaxSize(), listState) }
                waitForIdle()
                runOnIdle { assertEquals(8, listState.firstVisibleItemIndex) }
                onNodeWithText("Track 8").assertIsDisplayed()
                onNodeWithText("Track 7").assertDoesNotExist()
                onNodeWithText("Track 9").assertIsDisplayed()
                runBlocking { withContext(Dispatchers.Swing) { listState.scrollToItem(0) } }
                waitForIdle()
                onNodeWithText("Track 1").assertIsDisplayed()
                // Routine state updates must not pull the user away from older history.
                runOnIdle { state = state.copy(pendingScrobbles = 1) }
                waitForIdle()
                runOnIdle { assertEquals(0, listState.firstVisibleItemIndex) }
                runOnIdle { state = state.copy(queue = state.queue.advance()) }
                waitForIdle()
                runOnIdle { assertEquals(9, listState.firstVisibleItemIndex) }
                onNodeWithText("Track 10").assertIsDisplayed()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun queueHidesEmptySections() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val song = Song("one", "Track one", "Artist", "Album", 180, "flac")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(QueueUiRepository(LibrarySnapshot()), SilentPlayer(), scope)
            var state by mutableStateOf(MusicState(songs = listOf(song)))
            try {
                setContent { Queue(state, controller, Modifier.fillMaxSize()) }
                onNodeWithText("Previously played").assertDoesNotExist()
                onNodeWithText("Now playing").assertDoesNotExist()
                onNodeWithText("Added by you").assertDoesNotExist()
                onNodeWithText("Next from playlist / library").assertDoesNotExist()
                runOnIdle { state = state.copy(queue = PlaybackQueue(upcoming = listOf(QueueEntry("manual", song.id, true)))) }
                onNodeWithText("Added by you").assertExists()
                onNodeWithText("Next from playlist / library").assertDoesNotExist()
                runOnIdle { state = state.copy(queue = PlaybackQueue(upcoming = listOf(QueueEntry("context", song.id)))) }
                onNodeWithText("Added by you").assertDoesNotExist()
                onNodeWithText("Next from playlist / library").assertExists()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun queueShowsHistoryManualTracksAndPlaylistTracksSeparately() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 1000) {
            val root = Files.createTempDirectory("grieg-queue-ui").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(SubsonicRepository(root), SilentPlayer(), scope)
            val songs = (1..4).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val state = MusicState(songs = songs, queue = PlaybackQueue(
                current = QueueEntry("current", "2"),
                upcoming = listOf(QueueEntry("manual", "3", userAdded = true), QueueEntry("playlist", "4")),
                history = listOf(QueueEntry("history", "1")),
            ))
            try {
                setContent { Queue(state, controller, Modifier.fillMaxSize()) }
                onNodeWithText("Now playing").assertExists()
                val historyY = onNodeWithText("Previously played").fetchSemanticsNode().boundsInRoot.top
                val currentY = onNodeWithText("Now playing").fetchSemanticsNode().boundsInRoot.top
                assertTrue(historyY < currentY, "Previously played should appear above the current track")
                onNodeWithText("Added by you").assertExists()
                onNodeWithText("Next from playlist / library").assertExists()
                onNodeWithText("Previously played").performScrollTo().assertExists()
                onNodeWithText("Track 1").performScrollTo().assertExists()
                onNodeWithText("Track 2").performScrollTo().assertExists()
                onNodeWithContentDescription("Move Track 3 down").assertDoesNotExist()
                onNodeWithContentDescription("Remove Track 3 from queue").assertExists()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun queueCanBeReorderedByMouseAndManipulatedWithRightClick() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val songs = (1..4).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val repository = QueueUiRepository(LibrarySnapshot(songs = songs, downloaded = songs.map { it.id }.toSet(),
                queue = PlaybackQueue(QueueEntry("current", "1"),
                    listOf(QueueEntry("first", "2", true), QueueEntry("second", "3", true), QueueEntry("context", "4")))))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    Queue(state, controller, Modifier.fillMaxSize())
                }
                waitUntil { controller.state.value.ready }
                onNodeWithText("Track 2").performMouseInput {
                    moveTo(center)
                    press()
                    // A fast diagonal drag must reorder, never swipe-delete.
                    moveBy(Offset(-110f, 70f))
                    release()
                }
                waitUntil { controller.state.value.queue.upcoming.first().songId == "3" }
                assertEquals(setOf("first", "second", "context"),
                    controller.state.value.queue.upcoming.map { it.key }.toSet())
                onNodeWithText("Track 2").performMouseInput {
                    moveTo(center)
                    press()
                    moveBy(Offset(-160f, 0f))
                    release()
                }
                assertEquals(3, controller.state.value.queue.upcoming.size)
                onNodeWithText("Track 2").performMouseInput { click(button = MouseButton.Secondary) }
                onNodeWithText("Remove from queue").performClick()
                waitUntil { controller.state.value.queue.upcoming.none { it.key == "first" } }
                onNodeWithText("Track 4").performMouseInput { click(button = MouseButton.Secondary) }
                onNodeWithText("Play next").performClick()
                waitUntil { controller.state.value.queue.upcoming.first().songId == "4" }
                assertTrue(controller.state.value.queue.upcoming.first().userAdded)
                assertEquals("4", controller.state.value.queue.upcoming.last().songId)
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun rightClickMenuIsAnchoredAtPointerInsteadOfBelowTheRow() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 600) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(QueueUiRepository(LibrarySnapshot()), SilentPlayer(), scope)
            val song = Song("a", "Tall song row", "Artist", "Album", 90, "flac")
            try {
                setContent {
                    SongContextMenu(song, controller, Modifier.height(160.dp), onClick = {}) {
                        Box(Modifier.fillMaxSize()) { Text(song.title) }
                    }
                }
                val rowTop = onNodeWithText(song.title).fetchSemanticsNode().boundsInWindow.top
                onNodeWithText(song.title).performMouseInput {
                    click(Offset(20f, 10f), button = MouseButton.Secondary)
                }
                val playTop = onNodeWithText("Play").fetchSemanticsNode().boundsInWindow.top
                assertTrue(playTop >= rowTop && playTop < rowTop + 80f,
                    "Menu should open near the pointer, not below the 160dp row: $playTop")
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun queueContextMenusShareActionsAndRowsSkipToTheirEntryWithoutOptionsButtons() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val songs = (1..4).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val repository = QueueUiRepository(LibrarySnapshot(
                songs = songs, downloaded = songs.map { it.id }.toSet(),
                queue = PlaybackQueue(QueueEntry("current", "1"),
                    listOf(QueueEntry("first", "2"), QueueEntry("second", "3"), QueueEntry("third", "4"))),
            ))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    Queue(state, controller, Modifier.fillMaxSize())
                }
                waitUntil { controller.state.value.ready }
                onNodeWithText("Track 2").performMouseInput { click(button = MouseButton.Secondary) }
                onNodeWithText("Play").assertIsDisplayed()
                onNodeWithText("Play next").assertIsDisplayed()
                onNodeWithText("Add to queue").assertIsDisplayed()
                onNodeWithText("Remove from queue").assertIsDisplayed()
                onNodeWithText("Play").performClick()
                waitUntil { controller.state.value.queue.current?.key == "first" }
                onNodeWithContentDescription("Options for Track 3").assertDoesNotExist()
                onNodeWithText("Track 3").performMouseInput { click(button = MouseButton.Secondary) }
                onNodeWithText("Play").assertIsDisplayed()
                onNodeWithText("Play next").assertIsDisplayed()
                onNodeWithText("Add to queue").assertIsDisplayed()
                onNodeWithText("Remove from queue").assertIsDisplayed()
                onNodeWithText("Play").performClick()
                waitUntil { controller.state.value.queue.current?.key == "second" }
                onNodeWithText("Track 4").performClick()
                waitUntil { controller.state.value.queue.current?.key == "third" }
                assertTrue(controller.state.value.queue.upcoming.isEmpty())
                assertEquals(listOf("current", "first", "second"),
                    controller.state.value.queue.history.map { it.key })
                onNodeWithContentDescription("Options for Track 2").assertDoesNotExist()
                onNodeWithText("Track 2").performMouseInput { click(button = MouseButton.Secondary) }
                onNodeWithText("Remove from queue").assertDoesNotExist()
                onNodeWithText("Play").performClick()
                waitUntil { controller.state.value.queue.current?.key == "first" }
                assertEquals(listOf("second", "third"), controller.state.value.queue.upcoming.map { it.key })
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun queueSwipeRevealsRemovalWithoutMovingItsGestureSurface() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val songs = (1..3).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val repository = QueueUiRepository(LibrarySnapshot(songs = songs, downloaded = songs.map { it.id }.toSet(),
                queue = PlaybackQueue(QueueEntry("current", "1"),
                    listOf(QueueEntry("first", "2", true), QueueEntry("second", "3", true)))))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    Queue(state, controller, Modifier.fillMaxSize())
                }
                waitUntil { controller.state.value.ready }
                for ((title, direction) in listOf("Track 2" to 1f, "Track 3" to -1f)) {
                    val original = onNodeWithText(title).fetchSemanticsNode().positionInRoot
                    onNodeWithText(title).performTouchInput {
                        down(center)
                        moveBy(Offset(100f * direction, 0f))
                    }
                    onNodeWithText("Remove").assertIsDisplayed()
                    val moved = onNodeWithText(title).fetchSemanticsNode().positionInRoot
                    assertEquals(original.x + 100f * direction, moved.x, 2f)
                    assertEquals(original.y, moved.y, 2f)
                    onNodeWithText(title).performTouchInput { moveBy(Offset(20f * direction, 0f)) }
                    val further = onNodeWithText(title).fetchSemanticsNode().positionInRoot
                    assertEquals(original.x + 120f * direction, further.x, 2f)
                    onNodeWithText(title).performTouchInput { up() }
                    waitUntil { controller.state.value.queue.upcoming.none { songs.first { song -> song.id == it.songId }.title == title } }
                }
                onNodeWithText("Remove").assertDoesNotExist()
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
            }
        }
    }

    @Test
    fun queueSupportsTouchLongPressDragging() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1")
        runDesktopComposeUiTest(width = 600, height = 800) {
            val songs = (1..3).map { Song("$it", "Track $it", "Artist", "Album", 180, "flac") }
            val repository = QueueUiRepository(LibrarySnapshot(songs = songs, downloaded = songs.map { it.id }.toSet(),
                queue = PlaybackQueue(QueueEntry("current", "1"),
                    listOf(QueueEntry("first", "2", true), QueueEntry("second", "3", true)))))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
            val controller = MusicController(repository, SilentPlayer(), scope)
            try {
                setContent {
                    val state by controller.state.collectAsState()
                    Queue(state, controller, Modifier.fillMaxSize())
                }
                waitUntil { controller.state.value.ready }
                onNodeWithText("Track 2").performTouchInput {
                    down(center)
                    advanceEventTime(700)
                }
                mainClock.advanceTimeBy(700)
                onNodeWithText("Track 2").performTouchInput {
                    moveBy(Offset(-110f, 70f))
                    up()
                }
                waitUntil { controller.state.value.queue.upcoming.first().songId == "3" }
                assertEquals(2, controller.state.value.queue.upcoming.size)
                onNodeWithText("Play next").assertDoesNotExist()
                onNodeWithText("Track 2").performTouchInput { swipeLeft() }
                mainClock.advanceTimeBy(500)
                waitUntil { controller.state.value.queue.upcoming.none { it.key == "first" } }
                assertEquals(listOf("second"), controller.state.value.queue.upcoming.map { it.key })
                onNodeWithContentDescription("Remove Track 3 from queue").performClick()
                waitUntil { controller.state.value.queue.upcoming.isEmpty() }
            } finally {
                runBlocking { withContext(Dispatchers.Swing) { controller.close() } }
                scope.cancel()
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

    private class QueueUiRepository(
        private val snapshot: LibrarySnapshot,
        private val restoreGate: CompletableDeferred<Unit>? = null,
    ) : MusicRepository {
        override suspend fun restore(): LibrarySnapshot {
            restoreGate?.await()
            return snapshot
        }
        override suspend fun connect(url: String, username: String, password: String) = snapshot
        override suspend fun refresh() = snapshot.songs
        override suspend fun refreshPlaylists() = PlaylistCatalog(emptyList(), snapshot.songs)
        override suspend fun saveLocalPlaylist(playlist: Playlist) {}
        override suspend fun deleteLocalPlaylist(id: String) {}
        override suspend fun saveSettings(settings: AppSettings) {}
        override suspend fun download(song: Song, progress: (Long, Long) -> Unit) {}
        override suspend fun deleteDownload(song: Song) {}
        override fun localPath(song: Song) = "/local/${song.id}.flac"
        override suspend fun saveQueue(queue: PlaybackQueue) {}
        override suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue) {}
        override suspend fun flushScrobbles() = 0
        override suspend fun pendingScrobbles() = 0
        override fun now() = 0L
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
