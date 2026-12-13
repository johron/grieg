package github.johron.grieg

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

fun main() {
    if (System.getProperty("org.slf4j.simpleLogger.defaultLogLevel") == null) {
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    }
    // Skiko's OpenGL surface can retain its launch dimensions under XWayland
    // compositors. This audio-only UI does not need GPU rendering; raster rendering
    // follows AWT resize events reliably. Preserve explicit renderer overrides.
    if (System.getProperty("os.name").startsWith("Linux") &&
        System.getProperty("skiko.renderApi") == null && System.getenv("SKIKO_RENDER_API").isNullOrBlank()) {
        System.setProperty("skiko.renderApi", "SOFTWARE")
    }
    val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        ?: "${System.getProperty("user.home")}/.local/share"
    val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching {
            File(dataHome, "grieg/last-crash.log").apply { parentFile.mkdirs() }.printWriter().use {
                it.println("${java.time.Instant.now()} · ${thread.name}")
                error.printStackTrace(it)
            }
        }
        if (previousHandler != null) previousHandler.uncaughtException(thread, error)
        else error.printStackTrace()
    }
    application {
        val scope = rememberCoroutineScope()
        val controller = remember {
            MusicController(
                SubsonicRepository(File(dataHome, "grieg")), DesktopLocalPlayer(scope),
                scope, desktopIntegrationsAvailable = true
            )
        }
        val closeIntegrations = remember { mutableListOf<suspend () -> Unit>() }
        var closing by remember { mutableStateOf(false) }
        val shutdown: () -> Unit = {
            if (!closing) {
                closing = true
                scope.launch {
                    try {
                        closeIntegrations.toList().forEach { close ->
                            runCatching { close() }.onFailure { it.printStackTrace() }
                        }
                        runCatching { controller.close() }.onFailure { it.printStackTrace() }
                    } finally {
                        exitApplication()
                    }
                }
            }
        }
        Window(
            onCloseRequest = shutdown,
            title = "Grieg",
            icon = painterResource("grieg.png"),
            state = rememberWindowState(width = 1120.dp, height = 800.dp),
        ) {
            DisposableEffect(window) {
                configureLinuxWindowIdentity(window)
                onDispose {}
            }
            val mpris = remember {
                Mpris(
                    controller, scope,
                    raise = { window.isVisible = true; window.toFront(); window.requestFocus() }, quit = shutdown
                )
            }
            val discord = remember { DiscordPresence(controller, scope, allowArtworkUploads = true) }
            LaunchedEffect(Unit) { mpris.start() }
            DisposableEffect(mpris, discord) {
                val close: suspend () -> Unit = { discord.close(); withContext(Dispatchers.IO) { mpris.close() } }
                closeIntegrations += close
                onDispose { closeIntegrations -= close; mpris.close() }
            }
            App(controller)
        }
    }
}
