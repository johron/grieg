package github.johron.grieg

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AndroidPlaybackServiceTest {
    @Test
    fun directPlaybackSessionIsRegisteredWithoutAControllerConnection() {
        val serviceController = Robolectric.buildService(GriegPlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            // The app starts the service directly: no binding or onGetSession call occurs.
            val session = service.sessions.single()
            assertTrue(service.isSessionAdded(session))
            assertSame(AndroidMusic.audio.sessionPlayer, session.player)

            serviceController.destroy()
            assertFalse(service.isSessionAdded(session))

            // The process-scoped player survives service recreation, but needs a new session.
            val recreated = Robolectric.buildService(GriegPlaybackService::class.java).create()
            try {
                val newSession = recreated.get().sessions.single()
                assertTrue(recreated.get().isSessionAdded(newSession))
                assertSame(AndroidMusic.audio.sessionPlayer, newSession.player)
            } finally {
                recreated.destroy()
            }
        } finally {
            if (service.sessions.isNotEmpty()) serviceController.destroy()
            AndroidMusic.audio.close()
        }
    }
}
