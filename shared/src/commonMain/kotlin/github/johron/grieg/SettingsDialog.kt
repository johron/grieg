package github.johron.grieg

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

internal val shortcutHelp = listOf(
    "Ctrl+K" to "Command palette",
    "Ctrl+," to "Settings",
    "Ctrl+Space" to "Play / pause",
    "Ctrl+Right / Left" to "Next / previous track",
    "Alt+Right / Left" to "Seek forward / back 10 seconds",
    "Ctrl+Up / Down" to "Volume up / down",
    "Ctrl+Shift+S" to "Shuffle upcoming queue",
    "Ctrl+1 / 2 / 3" to "Library / playlists / queue",
)

@Composable
internal fun SettingsDialog(
    state: MusicState,
    controller: MusicController,
    onDismiss: () -> Unit,
    onRescanDownloads: () -> Unit = controller::reloadDownloads,
) {
    var tab by remember { mutableStateOf(if (state.account == null) "Server" else "Scrobbling") }
    var draft by remember { mutableStateOf(state.settings) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = 760.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text("Settings", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                ScrollRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("Server", "Scrobbling", "Storage") +
                        (if (controller.desktopIntegrationsAvailable) listOf("Desktop") else emptyList()) + "Keys").forEach { title ->
                        FilterChip(tab == title, { tab = title }, label = { Text(title) })
                    }
                }
                ScrollColumn(Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (tab) {
                        "Server" -> {
                            Text(state.account?.let { "Connected as ${it.username}\n${it.url}" } ?: "Connect Navidrome or OpenSubsonic.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            ServerConnectionForm(state, controller)
                        }
                        "Storage" -> {
                            Text("Downloads", fontWeight = FontWeight.Medium)
                            Text(controller.downloadLocation, fontSize = 13.sp)
                            Text("Audio files are grouped by server account. App updates keep your downloads.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!controller.desktopIntegrationsAvailable) Text(
                                "Wi-Fi only. Mobile data is never used for sync, downloads, covers or scrobbles. " +
                                    "Use unmetered Wi-Fi without a VPN. Downloaded music plays offline and in the background.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!controller.desktopIntegrationsAvailable) Text(
                                "Open Music/grieg in your file manager. Existing private downloads are moved here when possible; " +
                                    "their originals are kept until the public copy is complete. Login details and playlists remain private.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!controller.desktopIntegrationsAvailable) Text(
                                "After reinstalling, connect to the same server account and sync the library, then rescan. " +
                                    "Allow music and audio access when asked to find your existing files.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = onRescanDownloads) { Text("Rescan downloads") }
                        }
                        "Desktop" -> {
                            Text("Media controls", fontWeight = FontWeight.Medium)
                            Text(state.mprisStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("MPRIS connects media keys, knobs and your desktop's player controls.", fontSize = 12.sp)
                            HorizontalDivider()
                            SettingToggle("Discord presence", draft.discord.enabled) {
                                draft = draft.copy(discord = draft.discord.copy(enabled = it))
                            }
                            Text(state.discordStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(draft.discord.applicationId, {
                                draft = draft.copy(discord = draft.discord.copy(applicationId = it.trim()))
                            }, label = { Text("Discord application ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Text("Create an application at discord.com/developers/applications and paste its ID. " +
                                "Uses the running desktop Discord client, including Flatpak. No user token needed.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SettingToggle("Show when paused", draft.discord.showWhenPaused) {
                                draft = draft.copy(discord = draft.discord.copy(showWhenPaused = it))
                            }
                            SettingToggle("Hide track details", draft.discord.hideDetails) {
                                draft = draft.copy(discord = draft.discord.copy(hideDetails = it))
                            }
                            SettingToggle("Show album", draft.discord.showAlbum) {
                                draft = draft.copy(discord = draft.discord.copy(showAlbum = it))
                            }
                            SettingToggle("Show progress", draft.discord.showProgress) {
                                draft = draft.copy(discord = draft.discord.copy(showProgress = it))
                            }
                            Text("Status line", fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("artist", "track", "app").forEach { line ->
                                    FilterChip(draft.discord.displayLine == line, {
                                        draft = draft.copy(discord = draft.discord.copy(displayLine = line))
                                    }, label = { Text(line.replaceFirstChar { it.uppercase() }) })
                                }
                            }
                            OutlinedTextField(draft.discord.imageUrl, {
                                draft = draft.copy(discord = draft.discord.copy(imageUrl = it.trim()))
                            }, label = { Text("Cover URL or template (optional, HTTPS)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Text("Album art is automatic for MusicBrainz-tagged releases with Cover Art Archive images. " +
                                "Otherwise use a public cover URL with {coverArt} or {albumId}. Discord cannot read local files. " +
                                "The album name appears on the image when Show album is enabled.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(draft.discord.buttonLabel, {
                                draft = draft.copy(discord = draft.discord.copy(buttonLabel = it.take(32)))
                            }, label = { Text("Button text (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(draft.discord.buttonUrl, {
                                draft = draft.copy(discord = draft.discord.copy(buttonUrl = it.trim()))
                            }, label = { Text("Button URL (optional, HTTPS)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Text("Only public HTTPS URLs are used. Album covers are not uploaded and server credentials are never shared.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        "Scrobbling" -> {
                            SettingToggle("Navidrome / OpenSubsonic", draft.serverScrobbling) {
                                draft = draft.copy(serverScrobbling = it)
                            }
                            SettingToggle("ListenBrainz", draft.listenBrainzEnabled) {
                                draft = draft.copy(listenBrainzEnabled = it)
                            }
                            OutlinedTextField(draft.listenBrainzToken, { draft = draft.copy(listenBrainzToken = it) },
                                label = { Text("ListenBrainz user token") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth())
                            Text("Find your token at listenbrainz.org/settings/. Listens include the track, artist, album and time.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (draft.listenBrainzEnabled && draft.listenBrainzToken.isBlank()) {
                                Text("Enter a token to enable ListenBrainz.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                            }
                            Text("Submit after ${draft.listenedPercent}% or ${draft.scrobbleCapSeconds} seconds, whichever comes first.",
                                fontSize = 13.sp)
                            SettingSlider("Track listened", "${draft.listenedPercent}%", draft.listenedPercent.toFloat(), 10f..100f, 17) {
                                draft = draft.copy(listenedPercent = it.toInt())
                            }
                            SettingSlider("Maximum required listening", "${draft.scrobbleCapSeconds}s",
                                draft.scrobbleCapSeconds.toFloat(), 30f..600f, 18) {
                                draft = draft.copy(scrobbleCapSeconds = it.toInt())
                            }
                            SettingSlider("Minimum track length", "${draft.minimumTrackSeconds}s",
                                draft.minimumTrackSeconds.toFloat(), 0f..120f, 23) {
                                draft = draft.copy(minimumTrackSeconds = it.toInt())
                            }
                            Text("Seeking doesn't count as listening. Disabled destinations keep pending listens paused. " +
                                "Changing the ListenBrainz token won't redirect old listens to another account.",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${state.pendingScrobbles} pending listens", fontSize = 13.sp)
                            state.scrobbleError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                            TextButton(onClick = controller::retryScrobbles, enabled = !state.submittingScrobbles) {
                                Text(if (state.submittingScrobbles) "Submitting…" else "Retry saved settings")
                            }
                        }
                        else -> {
                            shortcutHelp.forEach { (keys, action) ->
                                Column {
                                    Text(keys, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                                    Text(action, fontSize = 13.sp)
                                }
                            }
                            Text("Shortcuts work with a physical keyboard. Playback shortcuts pause while typing in search. " +
                                "In the palette: ↑/↓ selects, Enter runs, Escape closes.", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Close") }
                    Button(onClick = {
                        controller.saveSettings(draft.copy(volume = state.settings.volume))
                        onDismiss()
                    }, enabled = !draft.listenBrainzEnabled || draft.listenBrainzToken.isNotBlank()) { Text("Save settings") }
                }
            }
        }
    }
}

@Composable
private fun SettingToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked, onChange)
    }
}

@Composable
private fun SettingSlider(label: String, valueLabel: String, value: Float, range: ClosedFloatingPointRange<Float>,
    steps: Int, onChange: (Float) -> Unit) {
    Column {
        Text("$label · $valueLabel", fontSize = 12.sp)
        Slider(value, onChange, valueRange = range, steps = steps)
    }
}
