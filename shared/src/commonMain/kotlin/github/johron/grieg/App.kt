package github.johron.grieg

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

private val Ink = Color(0xFF131512)
private val Panel = Color(0xFF1D201B)
private val Muted = Color(0xFF92998B)
private val Paper = Color(0xFFEBEEDC)
private val Lime = Color(0xFFD3ED8A)
private val colors = darkColorScheme(
    primary = Lime, onPrimary = Ink, background = Ink, onBackground = Paper,
    surface = Panel, onSurface = Paper, surfaceVariant = Color(0xFF292E25),
    onSurfaceVariant = Muted, outline = Color(0xFF41483A),
)

@Composable
fun App(controller: MusicController) {
    val state by controller.state.collectAsState()
    var page by remember { mutableStateOf("Library") }
    var settings by remember { mutableStateOf(false) }
    var palette by remember { mutableStateOf(false) }
    var editingText by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }
    LaunchedEffect(state.account != null) { if (state.account != null) rootFocus.requestFocus() }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.notice, state.account) {
        if (state.account == null) return@LaunchedEffect
        state.notice?.let {
            snackbar.showSnackbar(it, duration = SnackbarDuration.Short)
            controller.dismissNotice()
        }
    }
    CompositionLocalProvider(LocalArtwork provides state.artwork) {
    MaterialTheme(colorScheme = colors) {
        if (state.account == null) {
            val loginScroll = rememberScrollState()
            Box(Modifier.fillMaxSize().background(Ink).safeDrawingPadding().imePadding()) {
            Box(Modifier.fillMaxSize().padding(end = 12.dp).verticalScroll(loginScroll).padding(24.dp),
                contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Grieg", fontSize = 24.sp, fontWeight = FontWeight.Medium)
                    ServerConnectionForm(state, controller)
                }
            }
            Box(Modifier.matchParentSize()) {
                PlatformScrollbar(loginScroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
            }
            return@MaterialTheme
        }
        Scaffold(
            modifier = Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || settings || palette) false
                else when {
                    event.isCtrlPressed && event.key == Key.K -> { palette = true; true }
                    event.isCtrlPressed && event.key == Key.Comma -> { settings = true; true }
                    editingText -> false
                    event.isCtrlPressed && event.key == Key.Spacebar -> { controller.togglePlayback(); true }
                    event.isCtrlPressed && event.key == Key.DirectionRight -> { controller.next(); true }
                    event.isCtrlPressed && event.key == Key.DirectionLeft -> { controller.previous(); true }
                    event.isAltPressed && event.key == Key.DirectionRight -> { controller.seekBy(10_000); true }
                    event.isAltPressed && event.key == Key.DirectionLeft -> { controller.seekBy(-10_000); true }
                    event.isCtrlPressed && event.key == Key.DirectionUp -> { controller.setVolume(state.settings.volume + .05f); true }
                    event.isCtrlPressed && event.key == Key.DirectionDown -> { controller.setVolume(state.settings.volume - .05f); true }
                    event.isCtrlPressed && event.isShiftPressed && event.key == Key.S -> { controller.shuffleQueue(); true }
                    event.isCtrlPressed && event.key == Key.One -> { page = "Library"; true }
                    event.isCtrlPressed && event.key == Key.Two -> { page = "Playlists"; true }
                    event.isCtrlPressed && event.key == Key.Three -> { page = "Queue"; true }
                    else -> false
                }
            }.focusRequester(rootFocus).focusable(),
            containerColor = Ink,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                Column(Modifier.navigationBarsPadding()) {
                    state.player.error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    }
                    NowPlaying(state, controller)
                }
            },
        ) { insets ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(insets).padding(horizontal = 20.dp)) {
                val wide = maxWidth > 850.dp
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 24.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("g.", fontSize = 32.sp, fontWeight = FontWeight.Black, color = Lime)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("grieg", fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = 1.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { palette = true }) { Text("⌕", fontSize = 24.sp,
                            modifier = Modifier.semantics { contentDescription = "Commands (Ctrl+K)" }) }
                        TextButton(onClick = { settings = true }) { Text("Settings") }
                    }
                    if (!state.ready) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(page == "Library", { page = "Library" }, label = { Text("Library") })
                            FilterChip(page == "Playlists", { page = "Playlists" }, label = { Text("Playlists") })
                            if (!wide) FilterChip(page == "Queue", { page = "Queue" },
                                label = { Text("Queue · ${state.queue.upcoming.size}") })
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            if (page == "Playlists") {
                                PlaylistsPane(state, controller, Modifier.weight(1f))
                            } else if (wide || page == "Library") {
                                Library(state, controller, Modifier.weight(1f)) { editingText = it }
                            }
                            if (wide || page == "Queue") {
                                if (wide) VerticalDivider(color = colors.outline, modifier = Modifier.padding(bottom = 20.dp))
                                Queue(state, controller, if (wide) Modifier.width(300.dp) else Modifier.weight(1f))
                            }
                        }
                    }
                    if (state.busy) {
                        Text(state.status.orEmpty(), fontSize = 12.sp, color = Lime,
                            modifier = Modifier.padding(vertical = 8.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (state.downloadIds.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${state.activeDownloads.size} downloading · ${state.downloadIds.size - state.activeDownloads.size} queued",
                                Modifier.weight(1f), fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = controller::cancelDownload) { Text("Cancel all") }
                        }
                        state.activeDownloads.forEach { (id, progress) ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(state.songs.find { it.id == id }?.title.orEmpty(), Modifier.weight(1f),
                                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (progress != null) Text("${(progress * 100).toInt()}%", fontSize = 11.sp, color = Muted)
                            }
                        }
                    }
                }
            }
        }
        if (settings) {
            SettingsDialog(state, controller, onDismiss = { settings = false })
        }
        if (palette) {
            CommandPalette(state, controller, onDismiss = { palette = false },
                onNavigate = { page = it }, onSettings = { settings = true })
        }
    }
    }
}

@Composable
private fun Library(state: MusicState, controller: MusicController, modifier: Modifier, onTextFocus: (Boolean) -> Unit) {
    var onDevice by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { onTextFocus(false) } }
    val songs = remember(state.songs, state.downloaded, onDevice, query) {
        state.songs.filter {
            (if (onDevice) it.id in state.downloaded else true) &&
                (query.isBlank() || "${it.title} ${it.artist} ${it.album}".contains(query, ignoreCase = true))
        }
    }
    Column(modifier.fillMaxHeight()) {
        Text("Your library", fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Spacer(Modifier.height(6.dp))
        Text("${state.downloaded.size} on device · ${state.songs.size} in library · Original quality", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().onFocusChanged { onTextFocus(it.isFocused) }, singleLine = true,
            placeholder = { Text("Find a track, artist or album") }, shape = RoundedCornerShape(12.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(onDevice, { onDevice = true }, label = { Text("On device") })
            FilterChip(!onDevice, { onDevice = false }, label = { Text("Server") })
            Spacer(Modifier.weight(1f))
            TextButton(onClick = controller::refresh, enabled = !state.busy) { Text("Sync") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (onDevice) "READY WHEN YOU ARE" else "SERVER ORIGINALS",
                fontSize = 10.sp, letterSpacing = 1.5.sp, color = Muted, modifier = Modifier.weight(1f))
            if (onDevice) {
                TextButton(onClick = { controller.playAll(songs, shuffle = true) }, enabled = songs.isNotEmpty()) { Text("Shuffle") }
                TextButton(onClick = { controller.playAll(songs) }, enabled = songs.isNotEmpty()) { Text("Play all") }
            } else {
                TextButton(onClick = { controller.download(songs) },
                    enabled = !state.busy && !state.checkingDownloads && songs.any { it.id !in state.downloadIds }) {
                    Text(if (state.checkingDownloads) "Checking…" else if (songs.any { it.id !in state.downloaded }) "Save all" else "Check downloads")
                }
            }
        }
        if (songs.isEmpty()) {
            EmptyState(
                if (query.isNotBlank()) "Nothing here matches." else if (onDevice) "Make yourself at home." else "No tracks yet.",
                if (query.isNotBlank()) "Try another title, artist or album."
                else if (onDevice) "Open Server and save some music.\nIt stays available when you’re offline."
                else "Sync your server library to find your music.",
                Modifier.weight(1f),
            )
        } else {
            ScrollList(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp)) {
                items(songs, key = { it.id }) { song ->
                    val downloaded = song.id in state.downloaded
                    SwipeAction(enabled = downloaded, label = "＋  Add to top of queue", onSwipe = { controller.enqueue(song) }) {
                        SongRow(song, active = state.queue.current?.songId == song.id, controller = controller,
                            onClick = { if (downloaded) controller.play(song) else controller.download(listOf(song)) }) {
                            if (downloaded) {
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    SymbolButton("···", "Options for ${song.title}", { menu = true })
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem(text = { Text("Add to top of queue") },
                                            onClick = { controller.enqueue(song); menu = false })
                                        DropdownMenuItem(text = { Text("Add to bottom of queue") },
                                            onClick = { controller.enqueue(song, atBottom = true); menu = false })
                                        state.playlists.filter { it.local }.forEach { playlist ->
                                            DropdownMenuItem(text = { Text("Add to ${playlist.name}") },
                                                onClick = {
                                                    controller.saveLocalPlaylist(playlist.copy(songIds = playlist.songIds + song.id))
                                                    menu = false
                                                })
                                        }
                                        DropdownMenuItem(text = { Text("Remove download") },
                                            onClick = { controller.removeDownload(song); menu = false })
                                    }
                                }
                            } else {
                                SymbolButton(if (song.id in state.downloadIds) "…" else "↓",
                                     "Download ${song.title}",
                                    { controller.download(listOf(song)) }, enabled = !state.busy && song.id !in state.downloadIds)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Queue(
    state: MusicState,
    controller: MusicController,
    modifier: Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val songs = remember(state.songs) { state.songs.associateBy { it.id } }
    val drag = rememberQueueDragState(listState, state.queue, controller)
    LaunchedEffect(state.queue.current?.key) {
        // Item zero is the history heading when history exists. Keep only the last history row
        // above Now playing initially and on track changes; older rows remain scrollable.
        listState.scrollToItem(if (state.queue.history.size > 1) state.queue.history.size else 0)
    }
    Column(modifier.fillMaxHeight()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Queue", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = controller::clearQueue, enabled = state.queue.upcoming.isNotEmpty()) { Text("Clear upcoming") }
        }
        Row {
            TextButton(onClick = controller::shuffleQueue, enabled = state.queue.upcoming.size > 1) { Text("Shuffle") }
        }
        Text(if (isDesktopPlatform) "Drag to reorder · right-click for options"
            else "Hold to reorder · swipe to remove · tap for options", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(16.dp))
        ScrollList(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 20.dp)) {
            if (state.queue.history.isNotEmpty()) item("history-heading") {
                Text("Previously played", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 12.dp))
            }
            items(state.queue.history, key = { "history-${it.key}" }) { entry ->
                songs[entry.songId]?.let { song ->
                    SongRow(song, active = false, controller = controller,
                        onClick = { controller.playFromHistory(entry.key) }) {}
                }
            }
            songs[state.queue.current?.songId]?.let { song -> item("now-playing") {
                Text("Now playing", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 12.dp))
                SongRow(song, active = true, controller = controller, onClick = controller::togglePlayback) {}
            } }
            // Keep headings in actual playback order, including when Previous puts a playlist
            // track ahead of manually queued tracks. Entries never silently change provenance.
            state.queue.upcoming.forEachIndexed { index, entry ->
                val firstInSection = index == 0 || state.queue.upcoming[index - 1].userAdded != entry.userAdded
                if (firstInSection) item("section-${entry.key}") {
                    QueueSectionHeader(
                        if (entry.userAdded) "Added by you" else "Next from playlist / library", true,
                    ) { controller.clearQueueSection(entry.userAdded) }
                }
                item("next-${entry.key}") {
                    songs[entry.songId]?.let { song ->
                        var swipeOffset by remember { mutableFloatStateOf(0f) }
                        // Track the pointer on a stationary surface. Translating the input
                        // surface itself changes local coordinates and makes swipes oscillate.
                        val settledOffset by animateFloatAsState(swipeOffset,
                            animationSpec = if (swipeOffset != 0f) snap() else tween(160))
                        val visualOffset = if (swipeOffset != 0f) swipeOffset else settledOffset
                        val gestureModifier = Modifier.fillMaxWidth().zIndex(if (drag.key == entry.key) 1f else 0f)
                            .queueDrag(entry.key, onStart = {
                                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "next-${entry.key}" }?.let {
                                    drag.center = it.offset + it.size / 2f
                                    drag.key = entry.key
                                }
                            }, onMove = drag::moveBy, onEnd = drag::finish,
                                onSwipe = { controller.removeFromQueue(entry.key) },
                                onSwipeOffset = { swipeOffset = it })
                        Box(gestureModifier.then(if (drag.key == entry.key) Modifier else Modifier.clip(RoundedCornerShape(8.dp)))) {
                            if (visualOffset != 0f) {
                                Box(Modifier.matchParentSize().background(Color(0xFFB3261E))) {
                                    TextButton(onClick = { controller.removeFromQueue(entry.key) },
                                        modifier = Modifier.align(if (visualOffset > 0f) Alignment.CenterStart else Alignment.CenterEnd)) {
                                        Text("Remove", color = Color.White)
                                    }
                                }
                            }
                            SongRow(song, active = false, controller = controller, queueEntry = entry,
                                modifier = Modifier.graphicsLayer {
                                    translationX = visualOffset
                                    translationY = 0f
                                    alpha = 1f
                                    if (drag.key == entry.key) {
                                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "next-${entry.key}" }
                                        translationY = if (item != null) drag.center - item.offset - item.size / 2f else 0f
                                        alpha = .85f
                                    }
                                }, longPressMenu = false, openMenuOnClick = !isDesktopPlatform, onClick = {}) {
                                if (isDesktopPlatform) SymbolButton("×", "Remove ${song.title} from queue",
                                    { controller.removeFromQueue(entry.key) })
                            }
                        }
                    }
                }
            }
        }
        Text(
            if (state.pendingScrobbles == 0) "Scrobbles are up to date"
            else "${state.pendingScrobbles} pending listens · see Settings",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(vertical = 12.dp),
        )
    }
}

@Composable
private fun QueueSectionHeader(title: String, canClear: Boolean, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (canClear) TextButton(onClick = onClear) { Text("Clear") }
    }
}

@Composable
internal fun SongRow(
    song: Song,
    active: Boolean,
    onClick: () -> Unit,
    controller: MusicController,
    modifier: Modifier = Modifier,
    queueEntry: QueueEntry? = null,
    longPressMenu: Boolean = true,
    openMenuOnClick: Boolean = false,
    action: @Composable () -> Unit,
) {
    SongContextMenu(song, controller, modifier.fillMaxWidth(), queueEntry, longPressMenu, openMenuOnClick, onClick) {
        Row(Modifier.fillMaxWidth().background(Ink).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TrackTile(song, 46)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(song.title, color = if (active) Lime else Paper, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text("${song.artist} · ${song.album}", color = Muted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatTime(song.duration * 1000L), color = Muted, fontSize = 11.sp)
                Text(song.suffix.uppercase(), color = Lime.copy(alpha = 0.65f), fontSize = 8.sp, letterSpacing = 1.sp)
            }
            action()
        }
    }
}

@Composable
internal fun NowPlaying(state: MusicState, controller: MusicController) {
    val song = state.songs.find { it.id == state.queue.current?.songId }
    var seeking by remember(state.queue.current?.key) { mutableStateOf<Float?>(null) }
    val duration = state.player.durationMs.takeIf { it > 0 } ?: (song?.duration ?: 0) * 1000L
    val info: @Composable () -> Unit = {
        if (song != null) SongContextMenu(song, controller, onClick = controller::togglePlayback) {
            NowPlayingInfo(song)
        } else NowPlayingInfo(null)
    }
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            SymbolButton("↤", "Previous track", controller::previous, song != null || state.queue.history.isNotEmpty())
            FilledIconButton(onClick = controller::togglePlayback,
                enabled = song != null || state.queue.upcoming.isNotEmpty()) {
                Text(if (state.player.playing) "Ⅱ" else "▶",
                    modifier = Modifier.semantics { contentDescription = if (state.player.playing) "Pause" else "Play" })
            }
            SymbolButton("↦", "Next track", controller::next, song != null || state.queue.upcoming.isNotEmpty())
        }
    }
    val progress: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(formatTime(seeking?.toLong() ?: state.player.positionMs), color = Muted, fontSize = 10.sp)
            PlayerSlider((seeking ?: state.player.positionMs.toFloat()).coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                { seeking = it }, enabled = song != null,
                onValueChangeFinished = { seeking?.let { controller.seek(it.toLong()) }; seeking = null },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f).height(28.dp).semantics { contentDescription = "Playback position" })
            Text(formatTime(duration), color = Muted, fontSize = 10.sp)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 16.dp, vertical = 8.dp)) {
        val centerWidth = (maxWidth * .44f).coerceAtMost(580.dp)
        if (maxWidth > 760.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(Modifier.weight(1f)) { info() }
                Column(Modifier.width(centerWidth),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    controls()
                    progress()
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    CompactVolume(state, controller, Modifier.width(132.dp))
                }
            }
        } else {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { info() }
                    controls()
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { progress() }
                    CompactVolume(state, controller, Modifier.width(100.dp))
                }
            }
        }
    }
}

@Composable
private fun NowPlayingInfo(song: Song?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (song != null) {
            TrackTile(song, 48)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(song?.title ?: "No track selected", maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp, fontWeight = FontWeight.Medium)
            song?.let { Text(it.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun CompactVolume(state: MusicState, controller: MusicController, modifier: Modifier) {
    val volume by rememberUpdatedState(state.settings.volume)
    Row(modifier.pointerInput(controller) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Scroll) {
                    val delta = event.changes.sumOf { it.scrollDelta.y.toDouble() }.toFloat()
                    if (delta != 0f) {
                        controller.setVolume(controller.state.value.settings.volume - delta * .05f)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${(volume * 100).toInt()}", fontSize = 10.sp, color = Muted, modifier = Modifier.width(24.dp))
        PlayerSlider(volume, controller::setVolume,
            modifier = Modifier.weight(1f).height(28.dp).semantics { contentDescription = "Volume, ${(volume * 100).toInt()} percent" })
    }
}

@Composable
private fun PlayerSlider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null) {
    val slider = remember(valueRange) { SliderState(value, 0, valueRange) }
    slider.value = value
    Slider(state = slider, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Box(Modifier.size(10.dp).background(if (enabled) Lime else Muted, CircleShape)) },
        track = {
            val fraction = ((slider.value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                drawLine(colors.outline, Offset(0f, center.y), Offset(size.width, center.y), size.height, StrokeCap.Round)
                drawLine(if (enabled) Lime else Muted, Offset(0f, center.y),
                    Offset(size.width * fraction, center.y), size.height, StrokeCap.Round)
            }
        })
}
@Composable
private fun SwipeAction(
    enabled: Boolean,
    label: String,
    left: Boolean = false,
    onSwipe: () -> Unit,
    modifier: Modifier = Modifier,
    clipContent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    var drag by remember { mutableStateOf(0f) }
    val offset by animateFloatAsState(drag)
    val latestAction by rememberUpdatedState(onSwipe)
    Box(modifier.fillMaxWidth().then(if (clipContent) Modifier.clip(RoundedCornerShape(8.dp)) else Modifier)
        .background(if (drag != 0f) Color(0xFF354526) else Ink)) {
        if (drag != 0f) {
            Text(label, color = Lime, fontSize = 12.sp,
                modifier = Modifier.align(if (left) Alignment.CenterEnd else Alignment.CenterStart).padding(16.dp))
        }
        Box(Modifier.graphicsLayer { translationX = offset }.draggable(
            orientation = Orientation.Horizontal,
            enabled = enabled,
            state = rememberDraggableState { delta ->
                drag = if (left) (drag + delta).coerceIn(-threshold * 2, 0f)
                else (drag + delta).coerceIn(0f, threshold * 2)
            },
            onDragStopped = {
                if (kotlin.math.abs(drag) >= threshold) latestAction()
                drag = 0f
            },
        )) { content() }
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 32.dp), verticalArrangement = Arrangement.Center) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        Text(subtitle, color = Muted, fontSize = 13.sp, lineHeight = 21.sp)
    }
}

@Composable
internal fun SymbolButton(symbol: String, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
        Text(symbol, fontSize = 22.sp, color = if (enabled) Paper else Muted.copy(alpha = 0.3f))
    }
}
