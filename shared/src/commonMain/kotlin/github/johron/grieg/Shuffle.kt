package github.johron.grieg

import kotlin.random.Random

/**
 * A permutation, never repeated random draws. Randomized artist buckets are interleaved:
 * weighted choices keep it varied, while a dominant bucket is drained early enough to avoid
 * an unnecessary tail of the same artist. Explicit duplicate entries remain in the playlist.
 */
fun <T> humanShuffle(
    entries: List<T>,
    artist: (T) -> String,
    previousArtist: String? = null,
    random: Random = Random.Default,
): List<T> {
    fun normalized(value: String) = value.trim().lowercase()
    val buckets = entries.groupBy { normalized(artist(it)) }
        .mapValues { (_, tracks) -> tracks.shuffled(random).toMutableList() }.toMutableMap()
    val result = ArrayList<T>(entries.size)
    var previous = previousArtist?.let(::normalized)
    var beforePrevious: String? = null
    while (buckets.isNotEmpty()) {
        val alternatives = buckets.keys.filter { it != previous }.ifEmpty { buckets.keys.toList() }
        val remaining = entries.size - result.size
        val urgent = alternatives.filter { buckets.getValue(it).size * 2 >= remaining }
        val candidates = urgent.ifEmpty {
            alternatives.filter { it != beforePrevious }.ifEmpty { alternatives }
        }
        var pick = random.nextInt(candidates.sumOf { buckets.getValue(it).size })
        val selected = candidates.first { pick -= buckets.getValue(it).size; pick < 0 }
        val bucket = buckets.getValue(selected)
        result += bucket.removeAt(bucket.lastIndex)
        if (bucket.isEmpty()) buckets.remove(selected)
        beforePrevious = previous
        previous = selected
    }
    return result
}
