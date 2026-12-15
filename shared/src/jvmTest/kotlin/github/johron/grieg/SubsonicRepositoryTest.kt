package github.johron.grieg

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.*
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.*

class SubsonicRepositoryTest {
    private lateinit var root: File
    private lateinit var server: HttpServer
    private lateinit var repository: SubsonicRepository
    private val requests = mutableListOf<Pair<String, Map<String, String>>>()
    private var failScrobbles = false
    private var shortDownload = false
    private var failListenBrainz = false
    private var failPlaylist = false
    private var failArtwork = false
    private val image = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=")
    private val listens = mutableListOf<Pair<String, String>>()
    private val audio = byteArrayOf(0x66, 0x4c, 0x61, 0x43, 1, 2, 3, 4)
    private val otherOriginals = mapOf(
        "mp3" to "ID3-original-mp3".toByteArray(),
        "m4a" to "ftyp-original-m4a".toByteArray(),
        "opus" to "OggS-original-opus".toByteArray(),
    )
    private val url get() = "http://127.0.0.1:${server.address.port}/music"
    private val brainzUrl get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("grieg-test").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/music/rest/") { exchange ->
            val method = exchange.requestURI.path.substringAfterLast('/').removeSuffix(".view")
            val query = exchange.requestURI.rawQuery.split("&").associate {
                val (key, value) = it.split("=", limit = 2)
                URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
            }
            synchronized(requests) { requests += method to query }
            when (method) {
                "ping" -> respond(exchange, """{"status":"ok"}""")
                "search3" -> {
                    val songs = if (query["songOffset"] == "0") """
                        [{"id":"../../track?1","title":"First","artist":"Artist","album":"Album","duration":180,
                          "suffix":"flac","contentType":"audio/flac","size":8,"coverArt":"../../cover?1","albumId":"album-1",
                          "created":"2024-01-01T00:00:00Z"}]
                    """ else "[]"
                    respond(exchange, """{"status":"ok","searchResult3":{"song":$songs}}""")
                }
                "download" -> {
                    val original = otherOriginals[query["id"]] ?: audio
                    val data = if (shortDownload) original.copyOf(4) else original
                    exchange.responseHeaders.add("Content-Type", when (query["id"]) {
                        "mp3" -> "audio/mpeg"
                        "m4a" -> "audio/mp4"
                        "opus" -> "audio/ogg"
                        else -> "audio/flac"
                    })
                    exchange.sendResponseHeaders(200, data.size.toLong())
                    exchange.responseBody.use { it.write(data) }
                }
                "scrobble" -> respond(exchange, if (failScrobbles)
                    """{"status":"failed","error":{"code":0,"message":"Try later"}}""" else """{"status":"ok"}""")
                "getPlaylists" -> respond(exchange, """{"status":"ok","playlists":{"playlist":[{"id":"mix","name":"My server mix"}]}}""")
                "getPlaylist" -> respond(exchange, if (failPlaylist) """{"status":"failed","error":{"message":"Offline"}}""" else """
                    {"status":"ok","playlist":{"id":"mix","name":"My server mix","coverArt":"playlist-mix","entry":[
                      {"id":"../../track?1","title":"First","artist":"Artist","album":"Album","duration":180,"suffix":"flac","size":8},
                      {"id":"extra","title":"Extra","artist":"Second artist","album":"Other album","duration":120,"suffix":"flac","size":8},
                      {"id":"../../track?1","title":"First","artist":"Artist","album":"Album","duration":180,"suffix":"flac","size":8}
                    ]}}
                """)
                "getCoverArt" -> {
                    if (failArtwork) respond(exchange, """{"status":"failed","error":{"message":"No artwork"}}""")
                    else {
                        exchange.responseHeaders.add("Content-Type", "image/png")
                        exchange.sendResponseHeaders(200, image.size.toLong())
                        exchange.responseBody.use { it.write(image) }
                    }
                }
                "getAlbum" -> respond(exchange,
                    """{"status":"ok","album":{"musicBrainzId":"12345678-1234-1234-1234-123456789abc"}}""")
                else -> exchange.sendResponseHeaders(404, -1)
            }
            exchange.close()
        }
        server.createContext("/1/submit-listens") { exchange ->
            val body = exchange.requestBody.bufferedReader().use { it.readText() }
            synchronized(listens) { listens += exchange.requestHeaders.getFirst("Authorization") to body }
            val bytes = (if (failListenBrainz) """{"error":"Try later"}""" else """{"status":"ok"}""").toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (failListenBrainz) 503 else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
        repository = SubsonicRepository(root, brainzUrl)
    }

    @AfterTest
    fun cleanup() {
        server.stop(0)
        root.deleteRecursively()
    }

    private fun respond(exchange: HttpExchange, response: String) {
        val bytes = """{"subsonic-response":$response}""".toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun filterAndSortPreferencesSurviveRestart(): Unit = runBlocking {
        val settings = AppSettings(libraryOnDevice = false, songSort = SongSort.Artist, songSortDescending = false)
        repository.saveSettings(settings)
        assertEquals(settings, SubsonicRepository(root, brainzUrl).restore().settings)
    }

    @Test
    fun missingOrUnknownSortPreferencesUseNewestFirst(): Unit = runBlocking {
        File(root, "settings.json").writeText("""{"songSort":"unknown"}""")
        val settings = repository.restore().settings
        assertTrue(settings.libraryOnDevice)
        assertEquals(SongSort.DateAdded, settings.songSort)
        assertTrue(settings.songSortDescending)
    }

    @Test
    fun artworkIsDeduplicatedAccountScopedAndAvailableOffline(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        val playlist = repository.refreshPlaylists().playlists.single()
        val results = List(4) { async { repository.artwork(song.coverArt) } }.awaitAll()
        assertEquals(1, results.distinct().size)
        val uri = assertNotNull(results.first()?.localUri)
        assertTrue(uri.startsWith("file:///"), "Shells must be able to strip file:// and read the remaining path.")
        assertTrue(File(uri.removePrefix("file://")).isFile)
        assertContentEquals(image, File(URI(uri)).readBytes())
        assertTrue(File(URI(uri)).canonicalPath.startsWith(root.canonicalPath + File.separator))
        assertEquals(1, requests.count { it.first == "getCoverArt" })
        assertNotNull(repository.artwork(playlist.coverArt))
        val public = repository.publicAlbumArt(song.albumId)
        assertEquals("https://coverartarchive.org/release/12345678-1234-1234-1234-123456789abc/front-500", public)
        repository.connect(url, "other-account", "secret")
        assertNotEquals(uri, repository.artwork(song.coverArt)?.localUri)
        repository.connect(url, "user", "secret")
        val restarted = SubsonicRepository(root)
        val restored = restarted.restore()
        assertEquals(song.coverArt, restored.songs.first { it.id == song.id }.coverArt)
        assertEquals(playlist.coverArt, restored.playlists.single().coverArt)
        server.stop(0)
        assertEquals(uri, restarted.artwork(song.coverArt)?.localUri)
        assertEquals(public, restarted.publicAlbumArt(song.albumId))
    }

    @Test
    fun failedArtworkIsNotCachedAndCanBeRetried(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        failArtwork = true
        assertFailsWith<IllegalStateException> { repository.artwork("cover") }
        assertTrue(root.walkTopDown().none { it.extension in listOf("part", "image") })
        failArtwork = false
        assertNotNull(repository.artwork("cover")?.localUri)
    }

    @Test
    fun networkPolicyBlocksEveryRepositoryRequestWithoutAffectingOfflineRestore(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        repository.saveSettings(AppSettings(listenBrainzEnabled = true, listenBrainzToken = "token"))
        repository.enqueueScrobble(Scrobble("network-policy", song.id, 1000,
            listenBrainzPending = true), PlaybackQueue())
        val requested = mutableListOf<String>()
        val offline = SubsonicRepository(root, brainzUrl, openConnection = {
            requested += it.path
            throw java.io.IOException("Wi-Fi only")
        })
        assertEquals(song.id, offline.restore().songs.single().id)
        assertTrue(requested.isEmpty())
        assertFailsWith<java.io.IOException> { offline.refresh() }
        assertFailsWith<java.io.IOException> { offline.refreshPlaylists() }
        assertFailsWith<java.io.IOException> { offline.download(song) { _, _ -> } }
        assertFailsWith<java.io.IOException> { offline.artwork("cover-policy") }
        assertFailsWith<java.io.IOException> { offline.publicAlbumArt("album-policy") }
        assertFailsWith<java.io.IOException> { offline.flushScrobbles() }
        assertFailsWith<java.io.IOException> { offline.connect(url, "user", "secret") }
        assertTrue(requested.any { it.endsWith("/1/submit-listens") })
        assertEquals(1, offline.pendingScrobbles())
        assertNull(offline.localPath(song))
    }

    @Test
    fun rescanRecoversPublicDownloadsWithoutTheOldPrivateIndex(): Unit = runBlocking {
        val storage = FileAudioStorage(File(root, "public-music"))
        val original = SubsonicRepository(File(root, "original-install"), audioStorage = storage)
        original.connect(url, "user", "secret")
        val song = original.refresh().single()
        original.download(song) { _, _ -> }
        val path = assertNotNull(original.localPath(song))

        // A fresh private directory models reinstalling while public music survives.
        val reinstalled = SubsonicRepository(File(root, "new-install"), audioStorage = storage)
        assertNull(reinstalled.restore().account)
        assertTrue(reinstalled.connect(url, "other-user", "secret").downloaded.isEmpty())
        reinstalled.refresh()
        assertTrue(reinstalled.refreshDownloads().isEmpty())
        reinstalled.connect("$url/", "user", "secret")
        reinstalled.refresh()
        assertEquals(setOf(song.id), reinstalled.refreshDownloads())
        assertEquals(path, reinstalled.localPath(song))
        assertContentEquals(audio, File(path).readBytes())
        assertEquals(1, requests.count { it.first == "download" })
        assertEquals(setOf(song.id),
            SubsonicRepository(File(root, "new-install"), audioStorage = storage).restore().downloaded)
    }

    @Test
    fun rescanAndDownloadRepairAnExternallyDeletedOriginal(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        repository.download(song) { _, _ -> }
        assertEquals(setOf(song.id), repository.refreshDownloads())
        assertTrue(File(assertNotNull(repository.localPath(song))).delete())
        assertTrue(repository.refreshDownloads().isEmpty())
        repository.download(song) { _, _ -> }
        assertContentEquals(audio, File(assertNotNull(repository.localPath(song))).readBytes())
        assertEquals(2, requests.count { it.first == "download" })
    }

    @Test
    fun cachedOfflineRestoreDoesNotScanStorageOrContactServer(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        repository.download(song) { _, _ -> }
        val path = assertNotNull(repository.localPath(song))
        val entry = QueueEntry("cached", song.id)
        repository.saveQueue(PlaybackQueue(entry))
        var scans = 0
        var finds = 0
        val storage = object : AudioStorage {
            override val location = "test"
            override fun prepare(accountKey: String, songs: List<Song>) { scans++ }
            override fun find(accountKey: String, song: Song): String? { finds++; return null }
            override fun publish(accountKey: String, song: Song, source: File) = error("Unexpected publish")
            override fun delete(accountKey: String, song: Song) = error("Unexpected delete")
        }
        val restarted = SubsonicRepository(root, audioStorage = storage,
            openConnection = { error("Offline restore must never contact the server") })
        val snapshot = restarted.restore()
        assertNotNull(snapshot.account)
        assertEquals(setOf(song.id), snapshot.downloaded)
        assertEquals(entry, snapshot.queue.current)
        assertEquals(path, restarted.localPath(song))
        assertEquals(0, scans)
        assertEquals(0, finds)
        // The background scan replaces stale hints rather than trusting them forever.
        assertTrue(restarted.refreshDownloads().isEmpty())
        assertEquals(1, scans)
        assertNull(restarted.localPath(song))
        assertTrue(SubsonicRepository(root, audioStorage = storage).restore().downloaded.isEmpty())
    }

    @Test
    fun mp3M4aAndOpusAreDownloadedByteForByteWithoutTranscoding(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        for ((extension, bytes) in otherOriginals) {
            val song = Song(extension, extension, "Artist", "Album", 100, extension,
                contentType = if (extension == "m4a") "audio/mp4" else "", size = bytes.size.toLong())
            repository.download(song) { _, _ -> }
            val file = File(assertNotNull(repository.localPath(song)))
            assertEquals(extension, file.extension)
            assertContentEquals(bytes, file.readBytes())
        }
        val downloads = requests.filter { it.first == "download" }
        assertEquals(otherOriginals.keys, downloads.map { it.second["id"] }.toSet())
        downloads.forEach { (_, parameters) ->
            assertFalse(parameters.containsKey("maxBitRate"))
            assertFalse(parameters.containsKey("format"))
        }
        assertFalse(requests.any { it.first == "stream" })
    }

    @Test
    fun tokenAuthenticationPaginationAndOriginalDownloads() = runBlocking {
        repository.connect(url, "a user", "secret")
        val song = repository.refresh().single()
        repository.download(song) { _, _ -> }
        val local = File(assertNotNull(repository.localPath(song)))
        assertContentEquals(audio, local.readBytes())
        assertTrue(local.canonicalPath.startsWith(root.canonicalPath + File.separator))
        val ping = requests.first().second
        val expected = MessageDigest.getInstance("MD5").digest(("secret" + ping["s"]).toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, ping["t"])
        assertEquals("a user", ping["u"])
        assertFalse(ping.containsKey("p"))
        assertEquals(listOf("0", "1"), requests.filter { it.first == "search3" }.map { it.second["songOffset"] })
        val download = requests.single { it.first == "download" }.second
        assertEquals(song.id, download["id"])
        assertFalse(download.containsKey("maxBitRate"))
        assertTrue(requests.none { it.first == "stream" })
        assertFalse(File(root, "account.json").readText().contains("secret"))
    }

    @Test
    fun incompleteOriginalNeverBecomesPlayableAndCanBeRetried(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        shortDownload = true
        assertFailsWith<IllegalStateException> { repository.download(song) { _, _ -> } }
        assertNull(repository.localPath(song))
        assertTrue(root.walkTopDown().none { it.extension == "part" })
        shortDownload = false
        repository.download(song) { _, _ -> }
        assertNotNull(repository.localPath(song))
    }

    @Test
    fun offlineOutboxAndQueueSurviveRestartAndRetry() = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        repository.download(song) { _, _ -> }
        val entry = QueueEntry("play-1", song.id)
        val queue = PlaybackQueue(entry, listOf(QueueEntry("play-2", song.id, userAdded = true)), 42_000, 90_000, true,
            history = listOf(QueueEntry("play-0", song.id)))
        val scrobble = Scrobble(entry.key, song.id, 1_700_000_000_000)
        repository.enqueueScrobble(scrobble, queue)
        repository.enqueueScrobble(scrobble, queue)
        failScrobbles = true
        assertFailsWith<java.io.IOException> { repository.flushScrobbles() }
        val restarted = SubsonicRepository(root)
        val snapshot = restarted.restore()
        assertEquals(queue, snapshot.queue)
        assertEquals(setOf(song.id), snapshot.downloaded)
        assertEquals(1, snapshot.pendingScrobbles)
        failScrobbles = false
        assertEquals(0, restarted.flushScrobbles())
        assertEquals(0, SubsonicRepository(root).restore().pendingScrobbles)
        val submission = requests.last { it.first == "scrobble" }.second
        assertEquals(scrobble.timeMs.toString(), submission["time"])
        assertEquals("true", submission["submission"])
    }

    @Test
    fun switchingAccountsIsolatesDownloadsAndScrobbles() = runBlocking {
        repository.connect(url, "first", "secret")
        val song = repository.refresh().single()
        repository.download(song) { _, _ -> }
        repository.enqueueScrobble(Scrobble("play", song.id, 10), PlaybackQueue())
        val second = repository.connect(url, "second", "secret")
        assertTrue(second.downloaded.isEmpty())
        assertEquals(0, second.pendingScrobbles)
        assertNull(repository.localPath(song))
        val first = repository.connect(url, "first", "secret")
        assertEquals(setOf(song.id), first.downloaded)
        assertEquals(1, first.pendingScrobbles)
    }

    @Test
    fun playlistsKeepOrderDuplicatesAndNewMetadataOffline() = runBlocking {
        repository.connect(url, "user", "secret")
        repository.refresh()
        val fetched = repository.refreshPlaylists()
        val remote = fetched.playlists.single()
        assertEquals(listOf("../../track?1", "extra", "../../track?1"), remote.songIds)
        assertEquals(2, fetched.songs.size)
        val local = Playlist("local-mix", "My local mix", remote.songIds.reversed(), true)
        repository.saveLocalPlaylist(local)
        failPlaylist = true
        assertFailsWith<java.io.IOException> { repository.refreshPlaylists() }
        val restored = SubsonicRepository(root).restore()
        val savedLocal = restored.playlists.single { it.local }
        assertEquals(local, savedLocal.copy(addedAt = emptyList()))
        assertEquals(local.songIds.size, savedLocal.addedAt.size)
        assertTrue(savedLocal.addedAt.all { it > 0 })
        assertEquals(setOf(remote, savedLocal), restored.playlists.toSet())
        assertEquals(2, restored.songs.size)
        assertFailsWith<IllegalArgumentException> { repository.deleteLocalPlaylist(remote.id) }
        repository.deleteLocalPlaylist(local.id)
        assertEquals(listOf(remote), SubsonicRepository(root).restore().playlists)
        assertTrue(repository.connect(url, "different", "secret").playlists.isEmpty())
    }

    @Test
    fun additionDatesSurviveSyncAndOfflineRestart(): Unit = runBlocking {
        repository.connect(url, "user", "secret")
        val song = repository.refresh().single()
        assertEquals(1_704_067_200_000L, song.addedAt)
        assertEquals(song.addedAt, repository.refresh().single().addedAt)
        val remote = repository.refreshPlaylists().playlists.single()
        assertEquals(listOf(0L, 0L, 0L), remote.addedAt)
        val local = Playlist("local-dates", "Dates", listOf(song.id, song.id), true,
            addedAt = listOf(100, 200))
        repository.saveLocalPlaylist(local)
        repository.saveLocalPlaylist(local.copy(songIds = local.songIds + song.id))
        val restored = SubsonicRepository(root).restore()
        assertEquals(song.addedAt, restored.songs.first { it.id == song.id }.addedAt)
        val saved = restored.playlists.single { it.local }
        assertEquals(listOf(100L, 200L), saved.addedAt.take(2))
        assertTrue(saved.addedAt.last() > 200)
        assertEquals(remote.addedAt, repository.refreshPlaylists().playlists.single { !it.local }.addedAt)
    }

    @Test
    fun listenBrainzAcknowledgementDoesNotWaitForServerAndIsNotSentTwice() = runBlocking {
        repository.connect(url, "user", "secret")
        repository.saveSettings(AppSettings(listenBrainzEnabled = true, listenBrainzToken = "test-token"))
        repository.enqueueScrobble(Scrobble("both", "song", 1_700_000_000_123,
            listenBrainzPending = true, title = "A track", artist = "An artist", album = "An album", duration = 180), PlaybackQueue())
        failScrobbles = true
        assertFailsWith<java.io.IOException> { repository.flushScrobbles() }
        assertEquals(1, repository.pendingScrobbles())
        assertEquals("Token test-token", listens.single().first)
        val payload = Json.parseToJsonElement(listens.single().second).jsonObject
        assertEquals("single", payload["listen_type"]?.jsonPrimitive?.content)
        val listen = payload["payload"]!!.jsonArray.single().jsonObject
        assertEquals(1_700_000_000L, listen["listened_at"]?.jsonPrimitive?.long)
        val metadata = listen["track_metadata"]!!.jsonObject
        assertEquals("A track", metadata["track_name"]?.jsonPrimitive?.content)
        assertEquals("An artist", metadata["artist_name"]?.jsonPrimitive?.content)
        assertEquals("An album", metadata["release_name"]?.jsonPrimitive?.content)
        assertEquals(180, metadata["additional_info"]?.jsonObject?.get("duration")?.jsonPrimitive?.int)
        val restarted = SubsonicRepository(root, brainzUrl)
        restarted.restore()
        failScrobbles = false
        assertEquals(0, restarted.flushScrobbles())
        assertEquals(1, listens.size)
    }

    @Test
    fun serverAcknowledgementSurvivesListenBrainzFailureAndRestart() = runBlocking {
        repository.connect(url, "user", "secret")
        repository.saveSettings(AppSettings(listenBrainzEnabled = true, listenBrainzToken = "test-token"))
        repository.enqueueScrobble(Scrobble("both", "song", 1_700_000_000_000,
            listenBrainzPending = true, title = "Track", artist = "Artist"), PlaybackQueue())
        failListenBrainz = true
        assertFailsWith<java.io.IOException> { repository.flushScrobbles() }
        val restarted = SubsonicRepository(root, brainzUrl)
        assertEquals(1, restarted.restore().pendingScrobbles)
        failListenBrainz = false
        assertEquals(0, restarted.flushScrobbles())
        assertEquals(1, requests.count { it.first == "scrobble" })
        assertEquals(2, listens.size)
    }

    @Test
    fun disabledDestinationsAndChangedTokensNeverRedirectOldListens() = runBlocking {
        repository.connect(url, "user", "secret")
        val original = AppSettings(serverScrobbling = false, listenBrainzEnabled = true, listenBrainzToken = "original",
            volume = .35f, listenedPercent = 80, scrobbleCapSeconds = 300, minimumTrackSeconds = 60)
        repository.saveSettings(original)
        repository.enqueueScrobble(Scrobble("listen", "song", 1_700_000_000_000, serverPending = false,
            listenBrainzPending = true, title = "Track", artist = "Artist"), PlaybackQueue())
        repository.saveSettings(original.copy(listenBrainzEnabled = false))
        assertEquals(1, repository.flushScrobbles())
        assertTrue(listens.isEmpty())
        repository.saveSettings(original.copy(listenBrainzToken = "different-user"))
        assertEquals(1, repository.flushScrobbles())
        assertTrue(listens.isEmpty())
        repository.saveSettings(original)
        val restarted = SubsonicRepository(root, brainzUrl)
        assertEquals(original, restarted.restore().settings)
        assertEquals(0, restarted.flushScrobbles())
        assertEquals("Token original", listens.single().first)
        assertTrue(requests.none { it.first == "scrobble" })
    }

    @Test
    fun legacyOutboxStillSubmitsToNavidrome() = runBlocking {
        repository.connect(url, "user", "secret")
        repository.enqueueScrobble(Scrobble("legacy", "song", 1000), PlaybackQueue())
        val library = root.walkTopDown().single { it.name == "library.json" }
        val data = Json.parseToJsonElement(library.readText()).jsonObject
        library.writeText(JsonObject(data + ("outbox" to buildJsonArray {
            add(buildJsonObject { put("key", "legacy"); put("songId", "song"); put("timeMs", 1000) })
        })).toString())
        val restarted = SubsonicRepository(root, brainzUrl)
        restarted.restore()
        assertEquals(0, restarted.flushScrobbles())
        assertEquals(1, requests.count { it.first == "scrobble" })
        assertTrue(listens.isEmpty())
    }
}
