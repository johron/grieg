# Grieg

A minimal, local-first music player for **Android and Linux**, built from this Kotlin Multiplatform / Compose template.

## What it does

- Connects to Navidrome / OpenSubsonic using salted-token authentication.
- Syncs the server catalog and downloads **original lossless files** through `download.view`. No streaming or transcoding.
- Plays downloaded tracks offline, with seek, pause, restart and automatic queue advancement.
- Swipe a downloaded track **right to enqueue**; swipe a queue entry **left to remove**. Menus and reorder arrows work on desktop and with accessibility services.
- Restores the queue and playback position, paused, after restarting.
- Syncs server playlists for offline browsing, playback, queueing and lossless downloads. Create and edit local playlists, or save the current queue as one.
- Artist-aware shuffle creates a fixed shuffled queue, spacing artists where possible and playing every entry once.
- Configurable scrobbling to Navidrome/OpenSubsonic and optionally ListenBrainz, with independent durable retries.
- A small volume control beside the playback bar. Drag it, use the keyboard, or scroll the mouse wheel over it; the level is saved between sessions.
- Keyboard shortcuts and a searchable command palette.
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

## Playlists and shuffle

Open **Playlists**, then select a server or local playlist:

- **Play** replaces the current playback queue with the playlist in its saved order.
- **Shuffle** replaces the queue with an artist-spaced permutation.
- **Queue** appends its downloaded tracks, preserving order and intentional duplicate entries.
- **Save** downloads its missing lossless originals. Playback never falls back to streaming; undownloaded tracks are skipped with a notice.

Server playlists are read-only in Grieg; edit them on your server and sync. Local playlists can be created, renamed, reordered and deleted in Grieg. Add downloaded songs from their library **···** menus. **Queue → Save playlist** captures the current track and upcoming queue. Local playlists stay in the current server account's storage and are not uploaded.

Shuffle is a permutation, not a new random draw for each track. It shuffles within artist buckets, interleaves them using weighted choices, and avoids consecutive artists when possible. It also avoids immediately repeating the current artist when shuffling the upcoming queue. Explicit duplicate playlist entries remain intentional duplicates; the shuffle adds none. A single-artist or heavily imbalanced playlist necessarily has repeated artists.

## Scrobbling settings

**Settings → Scrobbling** lets you enable each destination independently, enter a ListenBrainz user token, and adjust the listened percentage, listening-time cap and minimum track length. Defaults remain 50%, four minutes and 30 seconds. Seeking and paused time do not count as listening. Save settings to apply changes.

Get your ListenBrainz user token from `https://listenbrainz.org/settings/`. Grieg submits the track title, artist, album, duration and listen time to the ListenBrainz API. The token is saved alongside the other private settings; it is sent in an authorization header.

The outbox records acknowledgements separately per destination. Disabling a destination pauses its pending submissions and stops collecting new ones for it. Changing the ListenBrainz token pauses listens queued for the previous token rather than submitting them to a different account; restoring that token resumes them. Settings show the pending count, last submission error and a retry action. Retries also happen on launch, sync and once a minute while the app is running.

## Desktop integration (Linux)

Grieg registers an **MPRIS** player on the session bus, so media keys, function-key media controls, desktop player widgets, lock-screen controls and media knobs work without extra tools. It exposes the standard `org.mpris.MediaPlayer2` and `org.mpris.MediaPlayer2.Player` interfaces: play/pause, next, previous/restart, stop, seek, position and volume. **Settings → Desktop** shows the connection status.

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
| Ctrl+Right / Left | Next track / restart |
| Alt+Right / Left | Seek forward / back 10 seconds |
| Ctrl+Up / Down | Volume ±5% |
| Ctrl+Shift+S | Shuffle upcoming queue |
| Ctrl+1 / 2 / 3 | Library / playlists / queue |

Playback shortcuts leave text-field editing alone. The palette and Settings shortcuts remain available while searching. Volume is application-local and persisted between sessions. On desktop, hovering the volume control and turning the mouse wheel changes it in 5% steps.

## Storage and formats

Downloaded audio is stored in a user-visible **`Music/grieg`** folder on Android, so it survives app updates and can be opened with a file manager or other music apps. Login details, library metadata, playlists, queue and the scrobble outbox remain in the app's private storage. Linux uses `$XDG_DATA_HOME/grieg` (normally `~/.local/share/grieg`), which is also where its metadata lives.

On Android 10 and later, completed downloads are published through MediaStore without broad storage permission. On Android 9 and older, Grieg asks for legacy storage access and writes to the same public Music folder. Existing downloads from earlier private-app-storage builds are copied into `Music/grieg` and their private originals are removed only after the public copy's size has been verified; a failed migration keeps the original playable and retries on the next launch or rescan. **Settings → Storage** shows the download location and offers **Rescan downloads**.

Each server URL / username pair has its own library, playlists, audio files, queue and scrobble outbox. Switching accounts retains the old account's local data. Volume and scrobbling preferences apply across server accounts.

Artwork lives in each account's private `artwork/` directory and is retained across launches and updates. Covers are fetched at up to 600px, deduplicated by cover ID, and published atomically after a complete download. Artwork failures leave a placeholder and retry on launch/sync. Use **Sync** once when upgrading an older catalog to fetch the new cover IDs. Local playlists use their first available track cover.

The password is not stored. The reusable salted authentication token is stored in private app storage / an owner-only configuration file on Linux. Prefer HTTPS; HTTP is supported for local servers. Server redirects are rejected, so enter the final server URL.

FLAC, WAV, AIFF, ALAC, APE, WavPack and DSD files are recognized as lossless. An ambiguous `.m4a` file is included only when the server identifies it as ALAC. Decoding depends on the platform: FLAC and PCM WAV are the most portable; libVLC supports more formats than Android's native decoders. A lossy server original is never converted and presented as lossless.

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
