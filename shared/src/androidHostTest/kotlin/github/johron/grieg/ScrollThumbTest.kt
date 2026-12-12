package github.johron.grieg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollThumbTest {
    @Test
    fun draggingThumbMapsTheWholeTrackToTheWholeScrollRange() {
        val thumb = scrollThumb(10_000, 500, 0, 500f, 24f)!!
        assertEquals(25f, thumb.length, .001f)
        assertEquals(0f, thumb.scrollOffset(12f, 12f), .001f)
        assertEquals(4750f, thumb.scrollOffset(249.5f, 12f), .001f)
        assertEquals(9500f, thumb.scrollOffset(487f, 12f), .001f)
        assertEquals(9500f, thumb.scrollOffset(1000f, 12f), .001f)
        assertEquals(0f, thumb.scrollOffset(-100f, 12f), .001f)
    }

    @Test
    fun grabbingAnAlreadyScrolledThumbDoesNotJump() {
        val thumb = scrollThumb(10_000, 500, 3000, 500f, 24f)!!
        assertEquals(3000f, thumb.scrollOffset(thumb.offset + 7f, 7f), .001f)
    }

    @Test
    fun largeListsKeepAMinimumThumbAndStillReachTheEnd() {
        val thumb = scrollThumb(1_000_000, 500, 999_500, 500f, 24f)!!
        assertEquals(24f, thumb.length, .001f)
        assertEquals(476f, thumb.offset, .001f)
        assertEquals(999_500f, thumb.scrollOffset(488f, 12f), .001f)
    }

    @Test
    fun nonScrollableOrUnknownContentHasNoThumb() {
        assertNull(scrollThumb(100, 500, 0, 500f, 24f))
        assertNull(scrollThumb(500, 500, 0, 500f, 24f))
        assertNull(scrollThumb(Int.MAX_VALUE, 500, 0, 500f, 24f))
        assertNull(scrollThumb(1000, 0, 0, 500f, 24f))
        assertNull(scrollThumb(1000, 500, 0, 0f, 24f))
    }
}
