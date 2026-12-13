package github.johron.grieg

import kotlin.test.Test
import kotlin.test.assertEquals

class SongSortTest {
    private val songs = listOf(
        Song("a", "zebra", "Alpha", "Second", 90, "flac"),
        Song("b", "Apple", "Zulu", "First", 240, "mp3"),
        Song("c", "middle", "beta", "Third", 120, "flac"),
    )

    @Test
    fun sortsTextCaseInsensitivelyAndDurationNumerically() {
        assertEquals(listOf("b", "c", "a"), sortedSongs(songs, SongSort.Title, false).map { it.value.id })
        assertEquals(listOf("a", "c", "b"), sortedSongs(songs, SongSort.Artist, false).map { it.value.id })
        assertEquals(listOf("b", "a", "c"), sortedSongs(songs, SongSort.Album, false).map { it.value.id })
        assertEquals(listOf("a", "c", "b"), sortedSongs(songs, SongSort.Duration, false).map { it.value.id })
        assertEquals(listOf("b", "c", "a"), sortedSongs(songs, SongSort.Duration, true).map { it.value.id })
    }

    @Test
    fun preservesDuplicateOccurrencesAndTheirOriginalPlaylistPositions() {
        val playlist = listOf(songs[0], songs[1], songs[0])
        assertEquals(listOf(1, 0, 2), sortedSongs(playlist, SongSort.Title, false).map { it.index })
        assertEquals(listOf(0, 1, 2), sortedSongs(playlist, SongSort.Order, false).map { it.index })
        assertEquals(listOf(2, 1, 0), sortedSongs(playlist, SongSort.Order, true).map { it.index })
        assertEquals(playlist, sortedSongs(playlist, SongSort.Order, false).map { it.value })
    }

    @Test
    fun dateAddedUsesNumericDatesAndKeepsUnknownDatesLastInBothDirections() {
        val dated = listOf(songs[0].copy(addedAt = 300), songs[1].copy(addedAt = 100), songs[2])
        assertEquals(listOf(1, 0, 2), sortedSongs(dated, SongSort.DateAdded, false).map { it.index })
        assertEquals(listOf(0, 1, 2), sortedSongs(dated, SongSort.DateAdded, true).map { it.index })
        // Playlist addition dates override library dates, even for duplicate songs.
        val duplicates = listOf(dated[0], dated[0], dated[1])
        assertEquals(listOf(1, 2, 0),
            sortedSongs(duplicates, SongSort.DateAdded, false, listOf(500, 100, 200)).map { it.index })
    }

    @Test
    fun defaultSortShowsNewestSongsFirst() {
        val settings = AppSettings()
        val dated = listOf(songs[0].copy(addedAt = 100), songs[1], songs[2].copy(addedAt = 300))
        assertEquals(listOf("c", "a", "b"),
            sortedSongs(dated, settings.songSort, settings.songSortDescending).map { it.value.id })
    }

    @Test
    fun playlistDatesFallBackToLibraryDatesButPreferOccurrenceDates() {
        val song = songs[0].copy(addedAt = 100)
        val playlist = Playlist("server:test", "Test", listOf("a", "a", "a"),
            addedAt = listOf(0, 300))
        val dates = playlist.songIds.indices.map { playlist.songAddedDate(it, song) }
        assertEquals(listOf(100L, 300L, 100L), dates)
        assertEquals(listOf(1, 0, 2),
            sortedSongs(List(3) { song }, SongSort.DateAdded, true, dates).map { it.index })
    }

    @Test
    fun playlistAdditionsPreserveExistingDatesAndDoNotInventHistoricalDates() {
        val legacy = Playlist("local-test", "Test", listOf("a", "a", "b"), local = true)
        val appended = legacy.copy(songIds = legacy.songIds + "a").trackAdditions(legacy, 500)
        assertEquals(listOf(0L, 0L, 0L, 500L), appended.addedAt)
        val renamed = appended.copy(name = "Renamed").trackAdditions(appended, 900)
        assertEquals(appended.addedAt, renamed.addedAt)
        val fresh = Playlist("local-new", "New", listOf("a", "b"), local = true).trackAdditions(null, 200)
        assertEquals(listOf(200L, 200L), fresh.addedAt)
        val remote = Playlist("server:new", "Remote", listOf("a", "b")).trackAdditions(null, 200)
        assertEquals(listOf(0L, 0L), remote.addedAt)
        assertEquals(listOf(0L, 0L, 600L),
            remote.copy(songIds = listOf("b", "a", "a"), addedAt = emptyList()).trackAdditions(remote, 600).addedAt)
    }
}
