package github.johron.grieg

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal actual fun formatAddedDate(timestamp: Long): String =
    if (timestamp <= 0) "—" else SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestamp))

internal fun parseAddedDate(value: String): Long {
    if (value.isBlank()) return 0
    // Subsonic dates may omit the zone or include fractions longer than milliseconds.
    val normalized = value.replace(Regex("\\.(\\d+)")) {
        "." + it.groupValues[1].take(3).padEnd(3, '0')
    }
    for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss")) {
        val parser = SimpleDateFormat(pattern, Locale.ROOT).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val position = java.text.ParsePosition(0)
        val date = parser.parse(normalized, position)
        if (date != null && position.index == normalized.length) return date.time.coerceAtLeast(0)
    }
    return 0
}
