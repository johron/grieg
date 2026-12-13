package github.johron.grieg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Both targets run on the JVM. This source set shares HTTP, atomic persistence and downloads
 * without duplicating them in Android and desktop implementations.
 */
class SubsonicRepository(
    private val root: File,
    private val listenBrainzUrl: String = "https://api.listenbrainz.org",
    private val audioStorage: AudioStorage = FileAudioStorage(root),
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : MusicRepository {
    override val downloadLocation get() = audioStorage.location
    private val lock = Mutex()
    private val submissionLock = Mutex()
    private val artworkLocks = Array(16) { Mutex() }

    @Volatile
    private var account: ServerAccount? = null
    private var songs = emptyList<Song>()
    private var queue = PlaybackQueue()
    private var outbox = emptyList<Scrobble>()
    private var playlists = emptyList<Playlist>()
    @Volatile
    private var downloadedPaths = emptyMap<String, String>()
    private var hasDownloadIndex = false
    @Volatile
    private var downloadsVerified = false

    @Volatile
    private var settings = AppSettings()
    private val json = Json { ignoreUnknownKeys = true }

    override fun now() = System.currentTimeMillis()

    override suspend fun restore(): LibrarySnapshot = withContext(Dispatchers.IO) {
        lock.withLock {
            root.mkdirs()
            val preferences = File(root, "settings.json")
            if (preferences.exists()) {
                val value = json.parseToJsonElement(preferences.readText()).jsonObject
                settings = AppSettings(
                    volume = (value["volume"]?.jsonPrimitive?.floatOrNull ?: 1f).coerceIn(0f, 1f),
                    serverScrobbling = value.boolean("serverScrobbling", true),
                    listenBrainzEnabled = value.boolean("listenBrainzEnabled"),
                    listenBrainzToken = value.string("listenBrainzToken"),
                    listenedPercent = value.int("listenedPercent", 50).coerceIn(1, 100),
                    scrobbleCapSeconds = value.int("scrobbleCapSeconds", 240).coerceIn(1, 1200),
                    minimumTrackSeconds = value.int("minimumTrackSeconds", 30).coerceIn(0, 300),
                    libraryOnDevice = value.boolean("libraryOnDevice", true),
                    songSort = SongSort.entries.find { it.name == value.string("songSort") } ?: SongSort.DateAdded,
                    songSortDescending = value.boolean("songSortDescending", true),
                    discord = value["discord"]?.jsonObject?.let {
                        DiscordSettings(
                            it.boolean("enabled"),
                            it.string("applicationId"),
                            it.boolean("showWhenPaused"),
                            it.boolean("hideDetails"),
                            it.boolean("showAlbum", true),
                            it.boolean("showProgress", true),
                            it.string("displayLine", "artist"),
                            it.string("imageUrl"),
                            it.string("buttonLabel"),
                            it.string("buttonUrl")
                        )
                    } ?: DiscordSettings(),
                )
            }
            val config = File(root, "account.json")
            if (config.exists()) {
                val value = json.parseToJsonElement(config.readText()).jsonObject
                account = ServerAccount(
                    value.string("url"),
                    value.string("username"),
                    value.string("token"),
                    value.string("salt")
                )
                readLibrary()
            }
            // New installations scan once; returning users open from the local index.
            snapshot(verifyDownloads = !hasDownloadIndex)
        }
    }

    override suspend fun connect(url: String, username: String, password: String): LibrarySnapshot =
        withContext(Dispatchers.IO) {
            val normalized = url.trim().trimEnd('/')
            val uri = try {
                URI(normalized)
            } catch (_: Exception) {
                throw IOException("Enter a valid server URL.")
            }
            require(
                uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank() &&
                        uri.userInfo == null && uri.query == null && uri.fragment == null
            ) {
                "Enter a full server URL, for example https://music.example.com."
            }
            require(username.isNotBlank() && password.isNotEmpty()) { "Enter your username and password." }
            val salt = ByteArray(16).also(SecureRandom()::nextBytes).hex()
            val candidate = ServerAccount(normalized, username.trim(), digest("MD5", password + salt), salt)
            api(candidate, "ping")
            submissionLock.withLock {
                lock.withLock {
                    // Save the old account's queue/outbox before selecting another isolated library.
                    if (account != null) writeLibrary()
                    account = candidate
                    songs = emptyList()
                    queue = PlaybackQueue()
                    outbox = emptyList()
                    playlists = emptyList()
                    downloadedPaths = emptyMap()
                    hasDownloadIndex = false
                    downloadsVerified = false
                    readLibrary()
                    atomicWrite(File(root, "account.json"), buildJsonObject {
                        put("url", candidate.url)
                        put("username", candidate.username)
                        put("token", candidate.token)
                        put("salt", candidate.salt)
                    }.toString())
                    snapshot()
                }
            }
        }

    override suspend fun refresh(): List<Song> = withContext(Dispatchers.IO) {
        val active = requireAccount()
        val fetched = linkedMapOf<String, Song>()
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val response = api(
                active, "search3", mapOf(
                    "query" to "", "artistCount" to "0", "albumCount" to "0",
                    "songCount" to "500", "songOffset" to offset.toString(),
                )
            )
            val page = response["searchResult3"]?.jsonObject?.get("song")?.jsonArray.orEmpty()
            if (page.isEmpty()) break
            val before = fetched.size
            page.forEach { element ->
                val value = element.jsonObject
                val song = Song(
                    id = value.string("id"), title = value.string("title", "Untitled"),
                    artist = value.string("artist", "Unknown artist"), album = value.string("album", "Unknown album"),
                    duration = value.int("duration"), suffix = value.string("suffix"),
                    contentType = value.string("contentType"), size = value.long("size"),
                    coverArt = value.string("coverArt"), albumId = value.string("albumId"),
                    addedAt = parseAddedDate(value.string("created")),
                )
                if (song.id.isNotBlank()) fetched[song.id] = song
            }
            check(fetched.size > before) { "Server did not advance library pagination." }
            offset += page.size
        }
        lock.withLock {
            check(account == active) { "Server changed during sync. Try again." }
            // Keep downloaded songs even if they have subsequently disappeared from the server.
            val referenced = playlists.flatMap { it.songIds }.toSet()
            val localOnly = songs.filter { it.id !in fetched && (localPath(it) != null || it.id in referenced) }
            val existing = songs.associateBy { it.id }
            val syncedAt = now()
            val dated = fetched.values.map { song ->
                song.copy(addedAt = song.addedAt.takeIf { it > 0 }
                    ?: existing[song.id]?.addedAt ?: syncedAt)
            }
            songs = (dated + localOnly).sortedWith(
                compareBy<Song> { it.artist.lowercase() }.thenBy { it.album.lowercase() }
                    .thenBy { it.title.lowercase() },
            )
            writeCatalog()
            songs
        }
    }

    override suspend fun refreshPlaylists(): PlaylistCatalog = withContext(Dispatchers.IO) {
        val active = requireAccount()
        val index = api(active, "getPlaylists")["playlists"]?.jsonObject?.get("playlist")?.jsonArray.orEmpty()
        val fetchedSongs = linkedMapOf<String, Song>()
        val fetched = index.map { item ->
            currentCoroutineContext().ensureActive()
            val summary = item.jsonObject
            val id = summary.string("id")
            val data = api(active, "getPlaylist", mapOf("id" to id))["playlist"]?.jsonObject
                ?: throw IOException("Server did not return playlist ${summary.string("name")}.")
            val entries = data["entry"]?.jsonArray.orEmpty().map { it.jsonObject.toSong() }
            entries.forEach { fetchedSongs[it.id] = it }
            Playlist(
                "server:$id", data.string("name", summary.string("name")), entries.map { it.id },
                coverArt = data.string("coverArt", summary.string("coverArt"))
            )
        }
        lock.withLock {
            check(account == active) { "Server changed during playlist sync." }
            // Refresh every playlist before committing, so partial network failures keep the cache.
            val previous = playlists.associateBy { it.id }
            val syncedAt = now()
            playlists = playlists.filter { it.local } + fetched.map {
                it.trackAdditions(previous[it.id], syncedAt)
            }
            val existing = songs.associateBy { it.id }
            songs = songs + fetchedSongs.values.filter { it.id !in existing }.map {
                it.copy(addedAt = it.addedAt.takeIf { date -> date > 0 } ?: syncedAt)
            }
            writeCatalog()
            writePlaylists()
            PlaylistCatalog(playlists, songs)
        }
    }

    override suspend fun saveLocalPlaylist(playlist: Playlist) = withContext(Dispatchers.IO) {
        lock.withLock {
            require(playlist.local && playlist.id.startsWith("local-") && playlist.name.isNotBlank()) { "Invalid local playlist." }
            val saved = playlist.trackAdditions(playlists.find { it.id == playlist.id }, now())
            playlists = playlists.filterNot { it.id == playlist.id } + saved
            writePlaylists()
        }
    }

    override suspend fun deleteLocalPlaylist(id: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            require(playlists.any { it.id == id && it.local }) { "Server playlists are managed on your server." }
            playlists = playlists.filterNot { it.id == id }
            writePlaylists()
        }
    }

    override suspend fun saveSettings(settings: AppSettings) = withContext(Dispatchers.IO) {
        lock.withLock {
            atomicWrite(File(root, "settings.json"), buildJsonObject {
                put("volume", settings.volume)
                put("libraryOnDevice", settings.libraryOnDevice)
                put("songSort", settings.songSort.name)
                put("songSortDescending", settings.songSortDescending)
                put("serverScrobbling", settings.serverScrobbling)
                put("listenBrainzEnabled", settings.listenBrainzEnabled)
                put("listenBrainzToken", settings.listenBrainzToken)
                put("listenedPercent", settings.listenedPercent)
                put("scrobbleCapSeconds", settings.scrobbleCapSeconds)
                put("minimumTrackSeconds", settings.minimumTrackSeconds)
                putJsonObject("discord") {
                    val discord = settings.discord
                    put("enabled", discord.enabled); put("applicationId", discord.applicationId)
                    put("showWhenPaused", discord.showWhenPaused); put("hideDetails", discord.hideDetails)
                    put("showAlbum", discord.showAlbum); put("showProgress", discord.showProgress)
                    put("displayLine", discord.displayLine); put("imageUrl", discord.imageUrl)
                    put("buttonLabel", discord.buttonLabel); put("buttonUrl", discord.buttonUrl)
                }
            }.toString())
            this@SubsonicRepository.settings = settings
        }
    }

    override suspend fun download(song: Song, progress: (Long, Long) -> Unit) {
        val caller = currentCoroutineContext()
        withContext(Dispatchers.IO) {
            val active = requireAccount()
            val key = accountKey(active)
            if (audioStorage.find(key, song) != null) return@withContext
            val partial = File(accountDirectory(active), "incoming/${storageHash(song.id)}.part")
            requireNotNull(partial.parentFile).mkdirs()
            val connection = connection(active, "download", mapOf("id" to song.id))
            try {
                checkHttp(connection)
                val type = connection.contentType.orEmpty().lowercase()
                if (type.contains("json") || type.contains("xml") || type.contains("text/")) {
                    throw IOException("Server returned an error instead of the original audio file.")
                }
                val total = connection.getHeaderFieldLong("Content-Length", -1)
                var bytes = 0L
                var lastProgress = 0L
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            bytes += count
                            if (now() - lastProgress > 150) {
                                withContext(caller) { progress(bytes, total) }
                                lastProgress = now()
                            }
                        }
                        output.fd.sync()
                    }
                }
                check(bytes > 0 && (total < 0 || bytes == total) && (song.size <= 0 || bytes == song.size)) {
                    "Incomplete or modified download. The original file was not saved."
                }
                currentCoroutineContext().ensureActive()
                audioStorage.publish(key, song, partial)
                lock.withLock {
                    audioStorage.find(key, song)?.let { path ->
                        downloadedPaths = downloadedPaths + (song.id to path)
                        writeLibrary()
                    }
                }
                withContext(caller) { progress(bytes, bytes) }
            } finally {
                connection.disconnect()
                partial.delete()
            }
        }
    }

    override suspend fun deleteDownload(song: Song) = withContext(Dispatchers.IO) {
        lock.withLock {
            audioStorage.delete(accountKey(requireAccount()), song)
            downloadedPaths = downloadedPaths - song.id
            writeLibrary()
        }
    }

    override fun localPath(song: Song): String? =
        account?.let {
            if (!downloadsVerified) downloadedPaths[song.id] ?: audioStorage.find(accountKey(it), song)
            else audioStorage.find(accountKey(it), song)
        }

    override suspend fun artwork(coverArt: String): Artwork? = withContext(Dispatchers.IO) {
        if (coverArt.isBlank()) return@withContext null
        val active = requireAccount()
        artworkLocks[(coverArt.hashCode() and Int.MAX_VALUE) % artworkLocks.size].withLock {
            val file = File(accountDirectory(active), "artwork/${storageHash(coverArt)}.image")
            if (file.isFile && file.length() > 0) return@withLock Artwork(file.toPath().toUri().toASCIIString())
            requireNotNull(file.parentFile).mkdirs()
            val partial = File(file.parentFile, "${file.name}.part")
            val connection = connection(active, "getCoverArt", mapOf("id" to coverArt, "size" to "600"))
            try {
                checkHttp(connection)
                check(connection.contentType.orEmpty().startsWith("image/")) { "Server did not return artwork." }
                val expected = connection.getHeaderFieldLong("Content-Length", -1)
                var bytes = 0L
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            check(bytes <= 8 * 1024 * 1024) { "Artwork is too large." }
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                check(bytes > 0 && (expected < 0 || bytes == expected)) { "Incomplete artwork." }
                atomicMove(partial, file)
                Artwork(file.toPath().toUri().toASCIIString())
            } finally {
                connection.disconnect()
                partial.delete()
            }
        }
    }


    override suspend fun publicAlbumArt(
        albumId: String
    ): String? = withContext(Dispatchers.IO) {
        if (albumId.isBlank()) return@withContext null

        val active = requireAccount()

        val mbidPattern = Regex(
            "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"
        )

        artworkLocks[
            (albumId.hashCode() and Int.MAX_VALUE) %
                    artworkLocks.size
        ].withLock<String?> {
            val file = File(
                accountDirectory(active),
                "artwork/album-${storageHash(albumId)}.json"
            )

            val cachedId = if (file.isFile) {
                runCatching {
                    json.parseToJsonElement(file.readText())
                        .jsonObject.string("musicBrainzId")
                }.getOrNull()
            } else {
                null
            }

            if (cachedId != null && mbidPattern.matches(cachedId)) {
                "https://coverartarchive.org/release/$cachedId/front-500"
            } else {
                val album = api(
                    active,
                    "getAlbum",
                    mapOf("id" to albumId)
                )["album"]?.jsonObject

                val mbid = album?.string("musicBrainzId").orEmpty()

                if (mbidPattern.matches(mbid)) {
                    requireNotNull(file.parentFile).mkdirs()

                    atomicWrite(
                        file,
                        buildJsonObject {
                            put("musicBrainzId", mbid)
                        }.toString()
                    )

                    "https://coverartarchive.org/release/$mbid/front-500"
                } else {
                    null
                }
            }
        }
    }


    override suspend fun refreshDownloads(): Set<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            scanDownloads()
            if (account != null) writeLibrary()
            downloadedPaths.keys.toSet()
        }
    }

    override suspend fun saveQueue(queue: PlaybackQueue) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (account != null) {
                this@SubsonicRepository.queue = queue
                writeLibrary()
            }
        }
    }

    override suspend fun enqueueScrobble(scrobble: Scrobble, queue: PlaybackQueue) = withContext(Dispatchers.IO) {
        lock.withLock {
            val item = scrobble.copy(
                listenBrainzPending = scrobble.listenBrainzPending && settings.listenBrainzToken.isNotBlank(),
                listenBrainzRecipient = if (scrobble.listenBrainzPending) digest(
                    "SHA-256",
                    settings.listenBrainzToken
                ) else "",
            )
            if ((item.serverPending || item.listenBrainzPending) && outbox.none { it.key == item.key }) outbox =
                outbox + item
            this@SubsonicRepository.queue = queue
            // The scrobble and the played marker are committed together.
            writeLibrary()
        }
    }

    override suspend fun pendingScrobbles(): Int = lock.withLock { outbox.size }

    override suspend fun flushScrobbles(): Int = withContext(Dispatchers.IO) {
        submissionLock.withLock {
            val active = account ?: return@withLock 0
            val pending = lock.withLock { outbox.toList() }
            var serverError: Exception? = null
            var listenBrainzError: Exception? = null
            for (item in pending) {
                currentCoroutineContext().ensureActive()
                if (item.serverPending && settings.serverScrobbling && serverError == null) {
                    try {
                        api(
                            active, "scrobble", mapOf(
                                "id" to item.songId, "time" to item.timeMs.toString(), "submission" to "true",
                            )
                        )
                        acknowledge(item.key, server = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        serverError = e
                    }
                }
                val prefs = settings
                if (item.listenBrainzPending && prefs.listenBrainzEnabled && prefs.listenBrainzToken.isNotBlank() &&
                    item.listenBrainzRecipient == digest(
                        "SHA-256",
                        prefs.listenBrainzToken
                    ) && listenBrainzError == null
                ) {
                    try {
                        submitListenBrainz(item, prefs.listenBrainzToken)
                        acknowledge(item.key, server = false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        listenBrainzError = e
                    }
                }
            }
            val errors = listOfNotNull(
                serverError?.let { "Navidrome: ${it.message}" },
                listenBrainzError?.let { "ListenBrainz: ${it.message}" },
            )
            if (errors.isNotEmpty()) throw IOException(errors.joinToString("\n"))
            lock.withLock { outbox.size }
        }
    }

    private suspend fun acknowledge(key: String, server: Boolean) = lock.withLock {
        outbox = outbox.map { item ->
            if (item.key != key) item else if (server) item.copy(serverPending = false)
            else item.copy(listenBrainzPending = false)
        }.filter { it.serverPending || it.listenBrainzPending }
        writeLibrary()
    }

    private fun submitListenBrainz(item: Scrobble, token: String) {
        val connection = openConnection(URI("$listenBrainzUrl/1/submit-listens").toURL())
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Token $token")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val payload = buildJsonObject {
                put("listen_type", "single")
                putJsonArray("payload") {
                    add(buildJsonObject {
                        put("listened_at", item.timeMs / 1000)
                        putJsonObject("track_metadata") {
                            put("track_name", item.title)
                            put("artist_name", item.artist)
                            if (item.album.isNotBlank()) put("release_name", item.album)
                            putJsonObject("additional_info") {
                                put("submission_client", "Grieg")
                                if (item.duration > 0) put("duration", item.duration)
                            }
                        }
                    })
                }
            }.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            checkHttp(connection)
            val response =
                json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject
            if (response.string("status") != "ok") throw IOException("ListenBrainz did not acknowledge the listen.")
        } finally {
            connection.disconnect()
        }
    }

    private fun scanDownloads() {
        val active = account ?: return
        val key = accountKey(active)
        audioStorage.prepare(key, songs)
        downloadedPaths = buildMap {
            songs.forEach { song -> audioStorage.find(key, song)?.let { put(song.id, it) } }
        }
        hasDownloadIndex = true
        downloadsVerified = true
    }

    private fun snapshot(verifyDownloads: Boolean = true): LibrarySnapshot {
        if (verifyDownloads) {
            scanDownloads()
            if (account != null) writeLibrary()
        }
        val downloaded = downloadedPaths.keys.toSet()
        queue = queue.copy(
            current = queue.current?.takeIf { it.songId in downloaded },
            upcoming = queue.upcoming.filter { it.songId in downloaded },
            history = queue.history.filter { it.songId in downloaded },
        )
        return LibrarySnapshot(account, songs, downloaded, queue, outbox.size, playlists, settings)
    }

    private fun requireAccount() = checkNotNull(account) { "Connect to a server first." }
    private fun accountKey(active: ServerAccount) = storageHash("${active.url}\n${active.username}")
    private fun accountDirectory(active: ServerAccount) =
        File(root, digest("SHA-256", "${active.url}\n${active.username}")).also { it.mkdirs() }

    private fun libraryFile() = File(accountDirectory(requireAccount()), "library.json")
    private fun catalogFile() = File(accountDirectory(requireAccount()), "catalog.json")
    private fun playlistsFile() = File(accountDirectory(requireAccount()), "playlists.json")

    private fun readLibrary() {
        val playlistFile = playlistsFile()
        playlists = if (!playlistFile.exists()) emptyList() else
            json.parseToJsonElement(playlistFile.readText()).jsonArray.map {
                val value = it.jsonObject
                Playlist(
                    value.string("id"), value.string("name"),
                    value["songIds"]?.jsonArray.orEmpty().map { id -> id.jsonPrimitive.content },
                    value.boolean("local"), value.string("coverArt"),
                    value["addedAt"]?.jsonArray.orEmpty().map { date -> date.jsonPrimitive.longOrNull ?: 0 },
                )
            }
        val catalog = catalogFile()
        songs =
            (if (catalog.exists()) json.parseToJsonElement(catalog.readText()).jsonArray else JsonArray(emptyList())).map { element ->
                val value = element.jsonObject
                Song(
                    value.string("id"), value.string("title"), value.string("artist"), value.string("album"),
                    value.int("duration"), value.string("suffix"), value.string("contentType"), value.long("size"),
                    value.string("coverArt"), value.string("albumId"), value.long("addedAt")
                )
            }
        val file = libraryFile()
        if (!file.exists()) return
        val data = json.parseToJsonElement(file.readText()).jsonObject
        val paths = data["downloadedPaths"]?.jsonObject
        hasDownloadIndex = paths != null
        downloadedPaths = paths?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        val saved = data["queue"]?.jsonObject
        fun decodeEntry(value: JsonElement): QueueEntry {
            val obj = value.jsonObject
            return QueueEntry(obj.string("key"), obj.string("songId"), obj.boolean("userAdded"))
        }
        queue = if (saved == null) PlaybackQueue() else PlaybackQueue(
            current = saved["current"]?.takeUnless { it is JsonNull }?.let(::decodeEntry),
            upcoming = saved["upcoming"]?.jsonArray.orEmpty().map(::decodeEntry),
            history = saved["history"]?.jsonArray.orEmpty().map(::decodeEntry),
            positionMs = saved.long("positionMs"), listenedMs = saved.long("listenedMs"),
            scrobbled = saved["scrobbled"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
        outbox = data["outbox"]?.jsonArray.orEmpty().map {
            val value = it.jsonObject
            Scrobble(
                value.string("key"), value.string("songId"), value.long("timeMs"),
                serverPending = value.boolean("serverPending", true),
                listenBrainzPending = value.boolean("listenBrainzPending"),
                listenBrainzRecipient = value.string("listenBrainzRecipient"),
                title = value.string("title"), artist = value.string("artist"), album = value.string("album"),
                duration = value.int("duration")
            )
        }
    }

    private fun writePlaylists() {
        atomicWrite(playlistsFile(), buildJsonArray {
            playlists.forEach { playlist ->
                add(buildJsonObject {
                    put("id", playlist.id); put("name", playlist.name); put("local", playlist.local)
                    put("coverArt", playlist.coverArt)
                    putJsonArray("addedAt") { playlist.addedAt.forEach { add(it) } }
                    putJsonArray("songIds") { playlist.songIds.forEach { add(it) } }
                })
            }
        }.toString())
    }

    private fun writeCatalog() {
        atomicWrite(catalogFile(), buildJsonArray {
            songs.forEach { song ->
                add(buildJsonObject {
                    put("id", song.id); put("title", song.title); put("artist", song.artist)
                    put("album", song.album); put("duration", song.duration); put("suffix", song.suffix)
                    put("contentType", song.contentType); put("size", song.size)
                    put("coverArt", song.coverArt); put("albumId", song.albumId)
                    put("addedAt", song.addedAt)
                })
            }
        }.toString())
    }

    private fun writeLibrary() {
        fun encodeEntry(entry: QueueEntry) = buildJsonObject {
            put("key", entry.key)
            put("songId", entry.songId)
            put("userAdded", entry.userAdded)
        }
        atomicWrite(libraryFile(), buildJsonObject {
            if (hasDownloadIndex) putJsonObject("downloadedPaths") {
                downloadedPaths.forEach { (id, path) -> put(id, path) }
            }
            putJsonObject("queue") {
                put("current", queue.current?.let(::encodeEntry) ?: JsonNull)
                putJsonArray("upcoming") { queue.upcoming.forEach { add(encodeEntry(it)) } }
                putJsonArray("history") { queue.history.forEach { add(encodeEntry(it)) } }
                put("positionMs", queue.positionMs); put("listenedMs", queue.listenedMs)
                put("scrobbled", queue.scrobbled)
            }
            putJsonArray("outbox") {
                outbox.forEach {
                    add(buildJsonObject {
                        put("key", it.key); put("songId", it.songId); put("timeMs", it.timeMs)
                        put("serverPending", it.serverPending); put("listenBrainzPending", it.listenBrainzPending)
                        put("listenBrainzRecipient", it.listenBrainzRecipient)
                        put("title", it.title); put("artist", it.artist); put("album", it.album); put(
                        "duration",
                        it.duration
                    )
                    })
                }
            }
        }.toString())
    }

    private fun api(active: ServerAccount, method: String, params: Map<String, String> = emptyMap()): JsonObject {
        val connection = connection(active, method, params)
        try {
            checkHttp(connection)
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val response = try {
                json.parseToJsonElement(body).jsonObject["subsonic-response"]?.jsonObject
            } catch (_: Exception) {
                null
            } ?: throw IOException("The server did not return an OpenSubsonic response.")
            if (response.string("status") != "ok") {
                val error = response["error"]?.jsonObject
                throw IOException(error?.string("message") ?: "The server rejected the request.")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun connection(active: ServerAccount, method: String, params: Map<String, String>): HttpURLConnection {
        val parameters = mapOf(
            "u" to active.username, "t" to active.token, "s" to active.salt,
            "v" to "1.16.1", "c" to "Grieg", "f" to "json"
        ) + params
        val query = parameters.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        return openConnection(URI("${active.url}/rest/$method.view?$query").toURL()).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            setRequestProperty("Accept-Encoding", "identity")
        }
    }

    private fun checkHttp(connection: HttpURLConnection) {
        if (connection.responseCode !in 200..299) {
            throw IOException("Server returned HTTP ${connection.responseCode}. Check the server address and credentials.")
        }
    }
}

private fun JsonObject.string(key: String, fallback: String = "") = this[key]?.jsonPrimitive?.contentOrNull ?: fallback
private fun JsonObject.int(key: String, fallback: Int = 0) = this[key]?.jsonPrimitive?.intOrNull ?: fallback
private fun JsonObject.long(key: String) = this[key]?.jsonPrimitive?.longOrNull ?: 0L
private fun JsonObject.boolean(key: String, fallback: Boolean = false) =
    this[key]?.jsonPrimitive?.booleanOrNull ?: fallback

private fun JsonObject.toSong() = Song(
    string("id"), string("title", "Untitled"),
    string("artist", "Unknown artist"), string("album", "Unknown album"), int("duration"),
    string("suffix"), string("contentType"), long("size"), string("coverArt"), string("albumId"),
    parseAddedDate(string("created"))
)

private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
private fun digest(algorithm: String, value: String) =
    MessageDigest.getInstance(algorithm).digest(value.toByteArray(Charsets.UTF_8)).hex()

private fun atomicWrite(file: File, value: String) {
    requireNotNull(file.parentFile).mkdirs()
    val temp = File(file.parentFile, "${file.name}.tmp")
    try {
        temp.createNewFile()
        temp.setReadable(false, false)
        temp.setWritable(false, false)
        temp.setReadable(true, true)
        temp.setWritable(true, true)
        temp.outputStream().use { output ->
            output.write(value.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        atomicMove(temp, file)
    } finally {
        temp.delete()
    }
}

private fun atomicMove(source: File, target: File) {
    // Both files share a directory. rename(2) is atomic on Android and Linux, including replacement.
    check(source.renameTo(target)) { "Could not save ${target.name}. Check available disk space." }
}
