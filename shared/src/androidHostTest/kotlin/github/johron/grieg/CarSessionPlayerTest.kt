package github.johron.grieg

import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CarSessionPlayerTest {
    @Test fun externalSelectionsGoThroughControllerInsteadOfLoadingCallerUris() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val audio = AndroidLocalPlayer(RuntimeEnvironment.getApplication(), scope)
        try {
            val selected = mutableListOf<Pair<List<MediaItem>, Int>>()
            audio.onSelect = { items, index -> selected.add(items to index) }
            val untrusted = MediaItem.Builder().setMediaId("song/test")
                .setUri("https://example.org/audio").build()
            val player = audio.sessionPlayer
            player.setMediaItem(untrusted)
            player.setMediaItem(untrusted, 100L)
            player.setMediaItem(untrusted, true)
            player.setMediaItems(listOf(untrusted))
            player.setMediaItems(listOf(untrusted), false)
            player.setMediaItems(listOf(untrusted, untrusted), 1, 0L)
            assertEquals(6, selected.size)
            assertEquals(1, selected.last().second)
            assertEquals(0, player.mediaItemCount)
        } finally {
            audio.close()
            scope.cancel()
        }
    }

    @Test fun skipButtonsUseTheAppQueue() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val audio = AndroidLocalPlayer(RuntimeEnvironment.getApplication(), scope)
        try {
            var next = 0
            var previous = 0
            audio.onNext = { next++ }
            audio.onPrevious = { previous++ }
            audio.sessionPlayer.seekToNext()
            audio.sessionPlayer.seekToNextMediaItem()
            audio.sessionPlayer.seekToPrevious()
            audio.sessionPlayer.seekToPreviousMediaItem()
            assertEquals(2, next)
            assertEquals(2, previous)
        } finally {
            audio.close()
            scope.cancel()
        }
    }
}
