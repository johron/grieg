# Grieg

A minimal, local-first music player for **Android and Linux**, built from this Kotlin Multiplatform / Compose template.

## What it does

- Connects to Navidrome / OpenSubsonic using salted-token authentication.
- Android networking is strictly Wi-Fi-only: login, sync, downloads, artwork and scrobbling use sockets and DNS bound to unmetered, non-VPN Wi-Fi. Losing Wi-Fi never falls back to mobile data; cached music and artwork remain available offline.
- Syncs the server catalog and downloads **original files in every format** through `download.view`, including MP3, M4A and FLAC. No streaming or transcoding.
- Plays downloaded tracks offline, with seek, pause, previous/next and automatic queue advancement. Playback history survives restarting the app.
- Swipe a downloaded track **right to add to the top of Up next**; track and playlist menus also offer **Add to bottom of queue**. Reorder upcoming tracks by dragging with a mouse or long-press dragging with a finger; dragging near an edge scrolls the queue. Touch swipe-to-remove works in either direction and reveals a red removal action. It requires a clearly horizontal gesture before a long press; a reorder drag can never turn into removal. Desktop queue rows have a remove button and never mouse-swipe-delete. Right-click songs in the library, playlists, queue, player or command palette for queue actions; touch long-press opens the same menu outside the draggable queue.
- Restores the queue and playback position, paused, after restarting.
- Returning sessions open from cached local metadata without showing login or waiting for the server. Download locations are indexed locally and checked in the background; older libraries build the index once on their first launch after upgrading.
- Spotify-style queue view shows now playing, tracks added by you, remaining playlist/library tracks and previously played tracks (tap one to replay). Manually added tracks take priority; top/bottom insertion applies within that manual queue. Each upcoming section can be cleared independently.
- Syncs server playlists for offline browsing, playback, queueing and original-quality downloads. Create and edit local playlists, or save the current queue as one.
- Artist-aware shuffle creates a fixed shuffled queue, spacing artists where possible and playing every entry once.
- Configurable scrobbling to Navidrome/OpenSubsonic and optionally ListenBrainz, with independent durable retries.
- A small volume control beside the playback bar. Drag it, use the keyboard, or scroll the mouse wheel over it; the level is saved between sessions.
- Keyboard shortcuts and a searchable command palette.
- Compact library and playlist tables with ascending/descending title, artist, album, date added and duration sorting. Narrow layouts use compact track rows and a sort menu; mobile navigation sits below the mini player. Library dates use the server's creation date when available, otherwise the first local sync date for new tracks. Playlist additions are tracked per occurrence from now on; older entries without a known date show “—” and sort last.
- Visible, draggable scrollbars on overflowing song, queue, playlist and command lists, settings and login. Drag with a mouse on desktop or a finger on Android.
- Native Linux **MPRIS** media controls (media keys, desktop player widgets and hardware knobs) and optional **Discord Rich Presence**.
- Downloads album and playlist covers for offline display in the library, queue, playlists, command palette and player. MPRIS and Android media metadata use the cached covers too.
- Uses Android Media3 with a foreground media session, notification / lock-screen controls, audio focus and headphone-disconnect handling. Linux uses libVLC.

## Run

Use JDK 21 and the Android SDK versions declared in `gradle/libs.versions.toml`. The Gradle wrapper is included.

```sh
# Linux: install VLC/libvlc with your distribution's package manager first
./gradlew :desktopApp:run

# Android APK: androidApp/build/outputs/apk/debug/androidApp-debug.apk
./gradlew :androidApp:assembleDebug

# Linux Debian package (requires dpkg tooling)
./gradlew :desktopApp:packageDeb

# Shared logic and local HTTP-server integration tests
./gradlew :shared:jvmTest
```

For Nix development, `nix develop` provides the JVM, Android tooling, Compose libraries and VLC. `local.properties` can point to an existing Android SDK with the template's API level installed.

## First listen

1. On the start screen, enter your server's full URL, username and password, then **Connect**. URL subpaths are supported. The same form is available later under **Settings → Server**.
2. Open **Library → Server**. Choose a track's download arrow, or **Save all** to download the filtered list.
3. Switch to **On device** and play. Downloads finish before a track becomes playable.
4. Swipe right on a track to queue it. Open **Queue** on mobile, or use the desktop sidebar.

**Sync** refreshes metadata and server playlists, caches their artwork and retries scrobbles. It does not automatically download the entire server's audio or delete local music. **Save all** skips existing downloads. Up to **three audio downloads** run at once; additional selections join the queue, with duplicates ignored. Individual failures leave other downloads running. The footer shows active progress and the queued count; **Cancel all** cancels both. Interrupted downloads can be retried. Downloads continue while the app process is alive; they are not scheduled background jobs.

The entire server catalog can be downloaded: there is no lossless-only policy or format exclusion. Format labels show each file's original extension (FLAC, MP3, M4A, etc.). Library counts distinguish all catalog tracks from downloaded originals. **Save all / Check downloads** scans storage before queueing, including files removed outside Grieg. Playlist track counts can include intentional duplicate entries; on-device library counts are unique tracks.

### Linux window resizing

The Nix launcher sets `_JAVA_AWT_WM_NONREPARENTING=1` by default so Java handles resizing under Hyprland and other non-reparenting window managers even when launched from a `.desktop` entry. Desktop launchers do not necessarily inherit variables exported by your terminal shell. An explicitly supplied value is preserved.

Linux defaults to Skiko's software renderer to avoid an OpenGL/XWayland issue where the content surface stays at its launch size and leaves a black area after resizing. Explicit `skiko.renderApi` / `SKIKO_RENDER_API` overrides are respected. For an older installed release, try:

```sh
JAVA_TOOL_OPTIONS=-Dskiko.renderApi=SOFTWARE grieg
```

The Nix package currently downloads the pinned 0.3.0 release JAR; it does not compile the checkout. To run current source use `nix develop --command ./gradlew :desktopApp:run`. To rebuild a distributable JAR:

```sh
nix develop --command ./gradlew :desktopApp:packageUberJarForCurrentOS
# Output: desktopApp/build/compose/jars/github.johron.grieg-linux-x64-1.0.0.jar
```

## Playlists and shuffle

Open **Playlists**, then select a server or local playlist:

- **Play** replaces the current playback queue with the playlist in its saved order.
- **Shuffle** replaces the queue with an artist-spaced permutation.
- **Queue** offers top (default) or bottom insertion for downloaded tracks, preserving playlist order and intentional duplicate entries.
- **Save** downloads all its missing originals regardless of format. Playback never falls back to streaming; undownloaded tracks are skipped with a notice.

Server playlists are read-only in Grieg; edit them on your server and sync. Local playlists can be created, renamed, reordered and deleted in Grieg. Add downloaded songs from their library **···** menus. **Queue → Save playlist** captures the current track and upcoming queue. Local playlists stay in the current server account's storage and are not uploaded.

Shuffle is a permutation, not a new random draw for each track. It shuffles within artist buckets, interleaves them using weighted choices, and avoids consecutive artists when possible. It also avoids immediately repeating the current artist when shuffling the upcoming queue. Explicit duplicate playlist entries remain intentional duplicates; the shuffle adds none. A single-artist or heavily imbalanced playlist necessarily has repeated artists.

## Scrobbling settings

**Settings → Scrobbling** lets you enable each destination independently, enter a ListenBrainz user token, and adjust the listened percentage, listening-time cap and minimum track length. Defaults remain 50%, four minutes and 30 seconds. Seeking and paused time do not count as listening. Save settings to apply changes.

Get your ListenBrainz user token from `https://listenbrainz.org/settings/`. Grieg submits the track title, artist, album, duration and listen time to the ListenBrainz API. The token is saved alongside the other private settings; it is sent in an authorization header.

The outbox records acknowledgements separately per destination. Disabling a destination pauses its pending submissions and stops collecting new ones for it. Changing the ListenBrainz token pauses listens queued for the previous token rather than submitting them to a different account; restoring that token resumes them. Settings show the pending count, last submission error and a retry action. Retries also happen on launch, sync and once a minute while the app is running.

## Desktop integration (Linux)

Grieg registers an **MPRIS** player on the session bus, so media keys, function-key media controls, desktop player widgets, lock-screen controls and media knobs work without extra tools. It exposes the standard `org.mpris.MediaPlayer2` and `org.mpris.MediaPlayer2.Player` interfaces: play/pause, next, previous, stop, seek, position and volume. **Settings → Desktop** shows the connection status.

**Discord Rich Presence** is optional and off by default. Create an application at `discord.com/developers/applications`, paste its numeric application ID into **Settings → Desktop**, and enable presence. Grieg talks to the running Discord desktop client over the local Unix socket (including Flatpak and Snap locations). No Discord user token, bot, gateway connection or cover upload is used.

Presence can be configured to:

- show only while playing, or also while paused;
- hide track details entirely;
- show or hide the album;
- show or hide the playback progress bar;
- choose whether the status line shows the artist, the track or just the app;
- show the current album cover and album name on hover, with an optional HTTPS button.

Discord cannot display local files or authenticate to your private music server. For albums tagged with a MusicBrainz release ID (returned by `getAlbum`), Grieg uses the public Cover Art Archive `front-500` URL. An image must exist there. For other libraries, **Cover URL or template** accepts a public HTTPS URL, optionally containing `{coverArt}` or `{albumId}`. This overrides automatic cover selection. A static URL works as a fallback app image. No server authentication tokens are added, and private images are not uploaded. Hiding track details also hides automatic/templated album images.

Presence shows the title, artist, cover and playback timestamps; Discord controls the final card rendering. It refreshes periodically to detect a disconnected client and reconnect. Both integrations shut down when the desktop app exits.

## Keyboard and command palette

Open the palette with **Ctrl+K** or the search button in the header. Search commands, downloaded tracks or playlist names. Use **↑/↓**, **Enter** and **Escape** to select, run and close.

| Shortcut | Action |
| --- | --- |
| Ctrl+K | Command palette |
| Ctrl+, | Settings |
| Ctrl+Space | Play / pause |
| Ctrl+Right / Left | Next / previous track |
| Alt+Right / Left | Seek forward / back 10 seconds |
| Ctrl+Up / Down | Volume ±5% |
| Ctrl+Shift+S | Shuffle upcoming queue |
| Ctrl+1 / 2 / 3 | Library / playlists / queue |

Playback shortcuts leave text-field editing alone. The palette and Settings shortcuts remain available while searching. Volume is application-local and persisted between sessions. On desktop, hovering the volume control and turning the mouse wheel changes it in 5% steps.

## Storage and formats

### Android background playback and network policy

Downloaded music continues playing with the screen locked, the app in the background, or its activity removed from Recents. A foreground Media3 service provides notification/lock-screen controls. Force-stopping the app or Android killing it still stops playback.

**Android never uses a cellular connection.** All server requests, audio/artwork downloads and scrobble submissions use sockets and DNS bound to an unmetered Wi-Fi network. Without one they fail closed; losing Wi-Fi cannot fall back to mobile data. Metered Wi-Fi and VPN networks are excluded as well. Local playback and cached artwork need no connection; pending scrobbles stay queued. This policy has no override. ExoPlayer's network media source is disabled entirely. A Wi-Fi router's upstream connection (for example, a separate phone's hotspot) is outside the app's control.

Downloaded audio is stored in a user-visible **`Music/grieg`** folder on Android, so it survives app updates and can be opened with a file manager or other music apps. Login details, library metadata, playlists, queue and the scrobble outbox remain in the app's private storage. Linux uses `$XDG_DATA_HOME/grieg` (normally `~/.local/share/grieg`), which is also where its metadata lives.

On Android 10 and later, completed downloads are published through MediaStore without broad storage permission. On Android 9 and older, Grieg asks for legacy storage access and writes to the same public Music folder. Existing downloads from earlier private-app-storage builds are copied into `Music/grieg` and their private originals are removed only after the public copy's size has been verified; a failed migration keeps the original playable and retries on the next launch or rescan. **Settings → Storage** shows the download location and offers **Rescan downloads**.

Each server URL / username pair has its own library, playlists, audio files, queue and scrobble outbox. Switching accounts retains the old account's local data. Volume and scrobbling preferences apply across server accounts.

Artwork lives in each account's private `artwork/` directory and is retained across launches and updates. Covers are fetched at up to 600px, deduplicated by cover ID, and published atomically after a complete download. Artwork failures leave a placeholder and retry on launch/sync. Use **Sync** once when upgrading an older catalog to fetch the new cover IDs. Local playlists use their first available track cover.

The password is not stored. The reusable salted authentication token is stored in private app storage / an owner-only configuration file on Linux. Prefer HTTPS; HTTP is supported for local servers. Server redirects are rejected, so enter the final server URL.

All server originals are downloaded unchanged, whether lossy or lossless. M4A does not need to be identified as ALAC. Decoding depends on the platform: libVLC supports more formats than Android's native decoders. Downloading never requests a different format or bitrate.

Scrobbles are removed from the outbox only after server acknowledgement. As with other retry-based clients, a lost acknowledgement can lead to a duplicate submission. Pending scrobbles for a different account resume when that account is selected again.

## Structure

- `shared/src/commonMain`: Compose UI, queue, playback coordination and scrobble policy.
- `shared/src/javaMain`: shared JVM HTTP client, token authentication, atomic downloads and persistence.
- `shared/src/androidMain`: Media3 playback and media session service.
- `shared/src/jvmMain`: local libVLC playback, MPRIS and Discord IPC.
- `androidApp`, `desktopApp`: platform entry points and packaging.

Tests cover queue identity/reordering, listening vs. seeking, local-only playback, shuffle permutations and artist spacing, playlist caching/order/duplicates, settings persistence, dual-destination acknowledgement/retry behavior, token changes, legacy outboxes, pagination, original downloads, incomplete-file cleanup, account isolation, Discord presence privacy/payloads and IPC framing, and MPRIS properties and controls against a live session bus. Live-server authentication, audible playback, MediaStore migration and mobile gestures should also be exercised on your devices.

Artwork cache isolation/offline reuse and the bounded download queue have regression tests. Run optional desktop UI and native VLC lifecycle tests in the development shell with:

```sh
GRIEG_NATIVE_TESTS=1 ./gradlew :shared:jvmTest --rerun-tasks
```

These need a display and libVLC. The UI tests exercise repeated command-palette dialogs and player-bar centering. VLC ignores external visualizer/window configuration, and shutdown cancels controller work before releasing native handles. Uncaught desktop JVM exceptions are recorded in `$XDG_DATA_HOME/grieg/last-crash.log` (normally `~/.local/share/grieg/last-crash.log`).

Desktop playback diagnostics are written to `$XDG_DATA_HOME/grieg/playback-<PID>.log`
(normally `~/.local/share/grieg/`). Each process has its own bounded log, with one rotated
`.previous` file. It records load/play/pause/seek commands, incoming MPRIS controls,
VLC state/buffering changes and backward clock jumps, without track titles, audio paths
or credentials. Logging uses a bounded background queue and never performs disk IO on
the playback thread. Disable it with `-Dgrieg.playback.trace=false`.
