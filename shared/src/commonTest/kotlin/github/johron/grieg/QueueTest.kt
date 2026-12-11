package github.johron.grieg

import kotlin.test.*

class QueueTest {
    @Test
    fun repeatedTracksHaveIndependentQueueEntries() {
        val first = QueueEntry("first", "same-song")
        val second = QueueEntry("second", "same-song")
        val last = QueueEntry("last", "another-song")
        val queue = PlaybackQueue(first).append(second).append(last)
        assertEquals(listOf(last, second), queue.move("last", -1).upcoming)
        assertEquals(listOf(last), queue.remove("second").upcoming)
        assertEquals(first, queue.remove("second").current)
        assertEquals(second, queue.advance().current)
    }

    @Test
    fun advancingResetsListeningAndPosition() {
        val queue = PlaybackQueue(QueueEntry("1", "a"), listOf(QueueEntry("2", "b")),
            positionMs = 180_000, listenedMs = 150_000, scrobbled = true)
        val next = queue.advance()
        assertEquals("b", next.current?.songId)
        assertEquals(0L, next.positionMs)
        assertEquals(0L, next.listenedMs)
        assertFalse(next.scrobbled)
        assertNull(next.advance().current)
    }

    @Test
    fun scrobblesRequireThirtySecondTracksAndHalfOrFourMinutesListened() {
        assertNull(scrobbleThresholdMs(29))
        assertEquals(15_000L, scrobbleThresholdMs(30))
        assertEquals(90_000L, scrobbleThresholdMs(180))
        assertEquals(240_000L, scrobbleThresholdMs(900))
    }

    @Test
    fun m4aIsNotAssumedToBeLossless() {
        fun song(suffix: String, type: String = "") = Song("1", "Track", "Artist", "Album", 100, suffix, type)
        assertTrue(song("FLAC").isLossless)
        assertFalse(song("mp3").isLossless)
        assertFalse(song("m4a", "audio/mp4").isLossless)
        assertTrue(song("m4a", "audio/alac").isLossless)
    }
}
