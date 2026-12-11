package github.johron.grieg

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

fun main() = application {
    val scope = rememberCoroutineScope()
    val controller = remember {
        val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            ?: "${System.getProperty("user.home")}/.local/share"
        MusicController(SubsonicRepository(File(dataHome, "grieg")), DesktopLocalPlayer(scope), scope, desktopIntegrationsAvailable = true)
    }
    val closeIntegrations = remember { mutableListOf<suspend () -> Unit>() }
    val shutdown: () -> Unit = {
        scope.launch {
            try {
                closeIntegrations.toList().forEach { close -> runCatching { close() } }
                runCatching { controller.close() }
            } finally {
                exitApplication()
            }
        }
    }
    Window(
        onCloseRequest = shutdown,
        title = "Grieg",
        state = rememberWindowState(width = 1120.dp, height = 800.dp),
    ) {
        val mpris = remember { Mpris(controller, scope,
            raise = { window.isVisible = true; window.toFront(); window.requestFocus() }, quit = shutdown) }
        val discord = remember { DiscordPresence(controller, scope) }
        LaunchedEffect(Unit) { mpris.start() }
        DisposableEffect(mpris, discord) {
            val close: suspend () -> Unit = { discord.close(); withContext(Dispatchers.IO) { mpris.close() } }
            closeIntegrations += close
            onDispose { closeIntegrations -= close; mpris.close() }
        }
        App(controller)
    }
}
