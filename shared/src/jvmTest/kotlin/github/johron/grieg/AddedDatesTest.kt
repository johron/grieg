package github.johron.grieg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddedDatesTest {
    @Test
    fun parsesServerDatesWithOffsetsAndOptionalFractionalSeconds() {
        val date = 1_704_067_200_000L
        assertEquals(date, parseAddedDate("2024-01-01T00:00:00Z"))
        assertEquals(date, parseAddedDate("2024-01-01T01:00:00+01:00"))
        assertEquals(date, parseAddedDate("2024-01-01T00:00:00"))
        assertEquals(date + 123, parseAddedDate("2024-01-01T00:00:00.123456Z"))
        assertEquals(date + 100, parseAddedDate("2024-01-01T00:00:00.1Z"))
        assertEquals(0, parseAddedDate("not a date"))
        assertEquals(0, parseAddedDate(""))
        assertEquals("—", formatAddedDate(0))
        assertTrue(formatAddedDate(date).isNotBlank())
    }
}
