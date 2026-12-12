package github.johron.grieg

import kotlin.test.*

class QueueTest {
    @Test
    fun manualQueuePlaysBeforeContextAndBottomMeansBottomOfManualQueue() {
        val context = QueueEntry("context", "a")
        val first = QueueEntry("first", "b", userAdded = true)
        val second = QueueEntry("second", "c", userAdded = true)
        val third = QueueEntry("third", "d", userAdded = true)
        val queue = PlaybackQueue(upcoming = listOf(context))
            .enqueue(listOf(first)).enqueue(listOf(second), atBottom = true).enqueue(listOf(third))
        assertEquals(listOf(third, first, second, context), queue.upcoming)
        assertEquals(queue, queue.move(second.key, 1))
        assertEquals(listOf(third, second, first, context), queue.move(second.key, -1).upcoming)
        assertTrue(queue.advance().current!!.userAdded)
        assertFalse(queue.advance().advance().advance().advance().current!!.userAdded)
    }

    @Test
    fun replayingHistoryPreservesForwardOrderAndEntrySources() {
        val history = listOf(QueueEntry("old", "a"), QueueEntry("manual", "b", userAdded = true))
        val current = QueueEntry("current", "c")
        val next = QueueEntry("next", "d", userAdded = true)
        val queue = PlaybackQueue(current, listOf(next), history = history)
        val replay = queue.replayHistory("old")
        assertEquals(history.first(), replay.current)
        assertTrue(replay.history.isEmpty())
        assertEquals(listOf(history.last(), current, next), replay.upcoming)
        assertEquals(queue, queue.replayHistory("missing"))
        assertEquals(queue, replay.advance().advance())
    }

    @Test
    fun prependIsNextWhileAppendIsLast() {
        val first = QueueEntry("1", "a")
        val next = QueueEntry("2", "b")
        val last = QueueEntry("3", "c")
        val queue = PlaybackQueue(first).append(last).prepend(next)
        assertEquals(first, queue.current)
        assertEquals(listOf(next, last), queue.upcoming)
    }

    @Test
    fun previousRetracesHistoryAndPreservesForwardQueue() {
        val entries = (1..3).map { QueueEntry("$it", "same-song") }
        val start = PlaybackQueue(entries[0], entries.drop(1))
        val last = start.advance().advance()
        assertEquals(entries.take(2), last.history)
        assertEquals(start.advance(), last.previous())
        assertEquals(start, last.previous().previous())
        assertEquals(start, start.previous())
        val ended = last.advance()
        assertNull(ended.current)
        assertEquals(last, ended.previous())
        assertEquals(ended, ended.advance())
    }

    @Test
    fun previousResetsPlaybackCounters() {
        val queue = PlaybackQueue(QueueEntry("2", "b"), positionMs = 12_000, listenedMs = 10_000,
            scrobbled = true, history = listOf(QueueEntry("1", "a")))
        val previous = queue.previous()
        assertEquals("a", previous.current?.songId)
        assertEquals(0L, previous.positionMs)
        assertEquals(0L, previous.listenedMs)
        assertFalse(previous.scrobbled)
        assertEquals(listOf(queue.current), previous.upcoming)
    }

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

}
