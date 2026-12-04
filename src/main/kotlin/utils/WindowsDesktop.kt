package utils

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import org.slf4j.LoggerFactory
import java.lang.ref.Reference

/**
 * The Windows calls JavaFX has no API for. Each JavaFX window is found by its title among this process's windows.
 * Call on the FX thread: the window that hides others from the taskbar is made there, so the FX thread's message
 * loop serves it.
 */
object WindowsDesktop {

    private const val GWLP_HWNDPARENT = -8
    private const val SW_HIDE = 0
    private const val SW_SHOWNA = 8
    private const val WS_EX_TRANSPARENT = 0x20
    private const val WS_EX_LAYERED = 0x80000
    private const val LWA_ALPHA = 0x2
    private const val WCA_ACCENT_POLICY = 19
    private const val ACCENT_DISABLED = 0
    private const val ACCENT_ENABLE_ACRYLICBLURBEHIND = 4
    private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
    private const val DWMWCP_DEFAULT = 0
    private const val DWMWCP_ROUND = 2

    private val log = LoggerFactory.getLogger("WindowsDesktop")

    val supported: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /**
     * Owns the windows kept off the taskbar. Windows gives a taskbar button and an Alt+Tab entry to a window
     * without an owner; one owned by a hidden window gets neither, and keeps its own title bar and buttons
     * (a tool window, the other way, loses minimise and maximise).
     */
    private val hiddenOwner: HWND by lazy {
        User32.INSTANCE.CreateWindowEx(0, "STATIC", "", 0, 0, 0, 0, 0, null, null, null, null)
    }

    /** This process's top-level window with [title], or null. */
    fun findWindow(title: String): HWND? {
        if (!supported) return null
        val pid = ProcessHandle.current().pid().toInt()
        var found: HWND? = null
        User32.INSTANCE.EnumWindows({ hwnd, _ ->
            val owner = IntByReference()
            User32.INSTANCE.GetWindowThreadProcessId(hwnd, owner)
            if (owner.value == pid) {
                val buffer = CharArray(512)
                val length = User32.INSTANCE.GetWindowText(hwnd, buffer, buffer.size)
                if (String(buffer, 0, length) == title) found = hwnd
            }
            found == null
        }, null)
        return found
    }

    /**
     * Takes [window] off the taskbar and out of Alt+Tab, or puts it back. A shown window is hidden and shown again
     * for the taskbar to notice, without taking the focus.
     */
    fun setOffTaskbar(window: HWND, off: Boolean) {
        val user32 = User32.INSTANCE
        val visible = user32.IsWindowVisible(window)
        if (visible) user32.ShowWindow(window, SW_HIDE)
        user32.SetWindowLongPtr(window, GWLP_HWNDPARENT, if (off) hiddenOwner.pointer else null)
        if (visible) user32.ShowWindow(window, SW_SHOWNA)
    }

    /**
     * Mouse clicks pass through [window] to whatever is under it, or stop doing so. Windows lets only a layered
     * window pass them, so one that is not layered yet is made layered, fully opaque, and stays so: JavaFX keeps
     * setting its alpha from then on, as it does for any window it has made see-through.
     */
    fun setClickThrough(window: HWND, through: Boolean) {
        val user32 = User32.INSTANCE
        val style = user32.GetWindowLong(window, WinUser.GWL_EXSTYLE)
        if (through && style and WS_EX_LAYERED == 0) {
            user32.SetWindowLong(window, WinUser.GWL_EXSTYLE, style or WS_EX_LAYERED)
            user32.SetLayeredWindowAttributes(window, 0, 255.toByte(), LWA_ALPHA)
        }
        val layered = user32.GetWindowLong(window, WinUser.GWL_EXSTYLE)
        user32.SetWindowLong(window, WinUser.GWL_EXSTYLE, if (through) layered or WS_EX_TRANSPARENT else layered and WS_EX_TRANSPARENT.inv())
    }

    /**
     * What is behind [window] shows through it blurred and tinted with [tintArgb], or plainly again. It stays blurred
     * while another program is active (the newer system backdrops turn solid then), and works on a JavaFX window
     * without a frame; Windows 11 rounds its corners, so the blur does not stick out past a rounded background.
     */
    fun setBlurBehind(window: HWND, blur: Boolean, tintArgb: Int) {
        try {
            applyAccent(window, blur, tintArgb)
        } catch (e: UnsatisfiedLinkError) {
            // An undocumented call some Windows build may lack: the panel then simply stays unblurred.
            log.warn("Could not ${if (blur) "blur" else "unblur"} what is behind the panel: ${e.message}")
        }
    }

    private fun applyAccent(window: HWND, blur: Boolean, tintArgb: Int) {
        val accent = AccentPolicy().apply {
            accentState = if (blur) ACCENT_ENABLE_ACRYLICBLURBEHIND else ACCENT_DISABLED
            // The tint is given as ABGR.
            gradientColor = (tintArgb and 0xFF00FF00.toInt()) or
                ((tintArgb shr 16) and 0xFF) or ((tintArgb and 0xFF) shl 16)
            write()
        }
        val data = CompositionData().apply {
            attribute = WCA_ACCENT_POLICY
            data = accent.pointer
            sizeOfData = accent.size()
        }
        if (!Composition.INSTANCE.SetWindowCompositionAttribute(window, data)) log.warn("Windows refused to ${if (blur) "blur" else "unblur"} what is behind the panel")
        // Only its address went in: it must outlive the call.
        Reference.reachabilityFence(accent)
        Dwm.INSTANCE.DwmSetWindowAttribute(
            window,
            DWMWA_WINDOW_CORNER_PREFERENCE,
            IntByReference(if (blur) DWMWCP_ROUND else DWMWCP_DEFAULT),
            4,
        )
    }

    @Suppress("FunctionName")
    private interface Composition : Library {
        /** Undocumented, but what every blur-behind window on Windows 10 and 11 uses. */
        fun SetWindowCompositionAttribute(window: HWND, data: CompositionData): Boolean

        companion object {
            val INSTANCE: Composition = Native.load("user32", Composition::class.java)
        }
    }

    @Suppress("FunctionName")
    private interface Dwm : Library {
        fun DwmSetWindowAttribute(window: HWND, attribute: Int, value: IntByReference, size: Int): Int

        companion object {
            val INSTANCE: Dwm = Native.load("dwmapi", Dwm::class.java)
        }
    }

    @Structure.FieldOrder("accentState", "accentFlags", "gradientColor", "animationId")
    class AccentPolicy : Structure() {
        @JvmField var accentState: Int = 0
        /** 2: the tint below is drawn over the blur. */
        @JvmField var accentFlags: Int = 2
        @JvmField var gradientColor: Int = 0
        @JvmField var animationId: Int = 0
    }

    @Structure.FieldOrder("attribute", "data", "sizeOfData")
    class CompositionData : Structure() {
        @JvmField var attribute: Int = 0
        @JvmField var data: Pointer? = null
        @JvmField var sizeOfData: Int = 0
    }
}
