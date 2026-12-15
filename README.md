# Grieg

A music player for Android and Linux, built with Kotlin Multiplatform and Compose.
Connect to a Navidrome or OpenSubsonic server, download your music, and listen offline.
Files are kept in their original format. No streaming or transcoding.

- Server and local playlists, an editable queue, and artist-aware shuffle.
- Scrobbling to your server and ListenBrainz.
- Offline artwork, keyboard shortcuts, and a command palette (`Ctrl+K`).
- Android Auto and lock-screen controls; Linux media keys via MPRIS.
- Optional Discord Rich Presence on Linux.

Android networking is Wi-Fi-only: unmetered, non-VPN connections, with no mobile-data
fallback. Downloaded music works without a connection.

## Getting started

Enter your server URL and credentials, then download tracks from **Library → Server**.
Switch to **On device** to play them. **Sync** refreshes the catalog and playlists;
it doesn't download your whole library.

Server playlists are read-only. Local playlists stay on your device.

### Android Auto

Connect and download music on your phone before driving, then select **Grieg** in
Android Auto. The car's native media interface provides large playback controls and
four browse destinations: **On device**, **Albums**, **Artists**, and **Playlists**.
Only downloaded tracks appear. **On device** includes one-tap **Shuffle all** and
the current **Queue**; albums, artists, and playlists include **Play all**.
Selecting a track in a collection plays it and the remaining downloaded tracks.
There are no voice controls, login forms, or download controls in the car.

For development, install the debug APK and use Android Auto's Desktop Head Unit
or a compatible car. Sideloaded builds may require enabling **Unknown sources**
in Android Auto's developer settings. Test browsing, playback, skip/seek, and
reconnection with the phone app closed and with networking disabled.

Music is stored in `Music/grieg` on Android and `$XDG_DATA_HOME/grieg`
(`~/.local/share/grieg` by default) on Linux. Each server account has separate local data.
Your password isn't saved, but a reusable authentication token is. Use HTTPS where possible.

## Build and run

Requires JDK 21 and the Android SDK versions in `gradle/libs.versions.toml`.
For Linux, install mpv/libmpv (mpv 0.38 or newer). `nix develop` provides the development dependencies.

```sh
# Run on Linux
./gradlew :desktopApp:run

# Build an Android debug APK
./gradlew :androidApp:assembleDebug

# Build a Debian package (requires dpkg)
./gradlew :desktopApp:packageDeb

# Run tests
./gradlew :shared:jvmTest
```

The Android APK is in `androidApp/build/outputs/apk/debug/`.
The Nix package uses a pinned release JAR, not the checkout; to run your changes,
use `nix develop --command ./gradlew :desktopApp:run`.
