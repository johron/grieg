package github.johron.grieg

import kotlin.random.Random
import kotlin.test.*

class ShuffleTest {
    @Test
    fun preservesEveryEntryAndSeparatesArtistsWhenPossible() {
        val songs = List(8) { "A-$it" } + List(5) { "B-$it" } + List(4) { "C-$it" }
        repeat(200) { seed ->
            val mixed = humanShuffle(songs, { it.substringBefore('-') }, random = Random(seed))
            assertEquals(songs.sorted(), mixed.sorted())
            assertTrue(mixed.zipWithNext().none { (a, b) -> a.first() == b.first() }, "artist collision for seed $seed")
        }
        assertNotEquals(humanShuffle(songs, { it.take(1) }, random = Random(1)),
            humanShuffle(songs, { it.take(1) }, random = Random(2)))
    }

    @Test
    fun keepsIntentionalDuplicatesAndAvoidsCurrentlyPlayingArtist() {
        val mixed = humanShuffle(listOf("A", "A", "B", "C"), { it }, "A", Random(9))
        assertNotEquals("A", mixed.first())
        assertEquals(listOf("A", "A", "B", "C"), mixed.sorted())
        assertEquals(listOf("A", "A", "A"), humanShuffle(listOf("A", "A", "A"), { it }))
        assertTrue(humanShuffle(emptyList<String>(), { it }).isEmpty())
    }

    @Test
    fun configurableThresholdUsesBothLimitsAndMinimumDuration() {
        val settings = AppSettings(listenedPercent = 80, scrobbleCapSeconds = 300, minimumTrackSeconds = 60)
        assertNull(scrobbleThresholdMs(59, settings))
        assertEquals(96_000L, scrobbleThresholdMs(120, settings))
        assertEquals(300_000L, scrobbleThresholdMs(600, settings))
    }
}
