package github.johron.grieg

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.Toolkit
import java.awt.Window

internal interface X11WindowIdentity : Library {
    fun XOpenDisplay(name: String?): Pointer?
    fun XSetClassHint(display: Pointer, window: NativeLong, hint: WindowClassHint): Int
    fun XSync(display: Pointer, discard: Boolean): Int
    fun XCloseDisplay(display: Pointer): Int
}

internal class WindowClassHint : Structure() {
    @JvmField var res_name: String = "github.johron.grieg"
    @JvmField var res_class: String = "github.johron.grieg"
    override fun getFieldOrder() = listOf("res_name", "res_class")
}

/** Set the X11/XWayland identity without reflecting into private JDK modules. */
internal fun configureLinuxWindowIdentity(window: Window) {
    if (!System.getProperty("os.name").startsWith("Linux") ||
        Toolkit.getDefaultToolkit().javaClass.name != "sun.awt.X11.XToolkit") return
    runCatching {
        // Create the peer before mapping so panels see the correct initial class.
        if (!window.isDisplayable) window.addNotify()
        Toolkit.getDefaultToolkit().sync()
        val x11 = Native.load("X11", X11WindowIdentity::class.java)
        val display = checkNotNull(x11.XOpenDisplay(null)) { "Cannot open the X11 display" }
        try {
            x11.XSetClassHint(display, NativeLong(Native.getWindowID(window)), WindowClassHint())
            x11.XSync(display, false)
        } finally {
            x11.XCloseDisplay(display)
        }
    }.onFailure { System.err.println("Could not set Grieg's window class: ${it.message}") }
}
