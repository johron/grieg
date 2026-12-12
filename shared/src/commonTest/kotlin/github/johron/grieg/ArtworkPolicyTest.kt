package github.johron.grieg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ArtworkPolicyTest {
    @Test
    fun onlyCachedLocalArtworkCanReachTheImageLoader() {
        assertEquals("file:///music/cover.image", localArtworkUri("file:///music/cover.image"))
        assertEquals("content://media/1", localArtworkUri("content://media/1"))
        assertNull(localArtworkUri("https://music.example/cover.jpg"))
        assertNull(localArtworkUri("http://music.example/cover.jpg"))
        assertNull(localArtworkUri("//music.example/cover.jpg"))
        assertNull(localArtworkUri(null))
    }
}
