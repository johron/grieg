package github.johron.grieg

import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.EventQueue
import java.awt.Frame
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

internal interface X11IdentityReader : X11WindowIdentity {
    fun XGetClassHint(display: Pointer, window: NativeLong, hint: ReadClassHint): Int
    fun XFree(pointer: Pointer): Int
}

internal class ReadClassHint : Structure() {
    @JvmField var name: Pointer? = null
    @JvmField var windowClass: Pointer? = null
    override fun getFieldOrder() = listOf("name", "windowClass")
}

class LinuxWindowIdentityTest {
    @Test
    fun setsBothWindowClassFieldsBeforeMapping() {
        assumeTrue(System.getenv("GRIEG_NATIVE_TESTS") == "1" &&
            System.getProperty("os.name").startsWith("Linux") && System.getenv("DISPLAY") != null)
        EventQueue.invokeAndWait {
            val window = Frame()
            try {
                configureLinuxWindowIdentity(window)
                val x11 = Native.load("X11", X11IdentityReader::class.java)
                val display = checkNotNull(x11.XOpenDisplay(null))
                val hint = ReadClassHint()
                try {
                    assertNotEquals(0, x11.XGetClassHint(display, NativeLong(Native.getWindowID(window)), hint))
                    assertEquals("github.johron.grieg", hint.name?.getString(0))
                    assertEquals("github.johron.grieg", hint.windowClass?.getString(0))
                } finally {
                    hint.name?.let { x11.XFree(it) }
                    hint.windowClass?.let { x11.XFree(it) }
                    x11.XCloseDisplay(display)
                }
            } finally {
                window.dispose()
            }
        }
    }
}
