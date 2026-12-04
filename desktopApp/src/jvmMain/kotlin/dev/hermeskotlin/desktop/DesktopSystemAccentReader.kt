package dev.hermeskotlin.desktop

import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import dev.hermeskotlin.ui.DesktopSystemAccent
import java.util.concurrent.atomic.AtomicBoolean
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.Container
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.Variant

@DBusInterfaceName("org.freedesktop.portal.Settings")
internal interface AccentSettingsPortal : DBusInterface {
    fun Read(namespace: String, key: String): Variant<*>
}

/** Native system accent reads happen on a worker and are requested at launch and whenever the main window regains focus. */
internal object DesktopSystemAccentReader {
    internal enum class Host { WINDOWS, MACOS, LINUX, OTHER }
    private val reading = AtomicBoolean()

    fun refresh() {
        if (!reading.compareAndSet(false, true)) return
        Thread({
            try {
                val color = read(System.getProperty("os.name").orEmpty())
                DesktopSystemAccent.publish(color)
            } finally {
                reading.set(false)
            }
        }, "kyllene-system-accent").apply { isDaemon = true }.start()
    }

    internal fun host(osName: String): Host = when {
        osName.startsWith("Windows", ignoreCase = true) -> Host.WINDOWS
        osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Darwin", ignoreCase = true) -> Host.MACOS
        osName.startsWith("Linux", ignoreCase = true) -> Host.LINUX
        else -> Host.OTHER
    }

    internal fun read(osName: String, linuxRead: () -> Int? = ::linuxAccent): Int? = when (host(osName)) {
        Host.WINDOWS -> windowsAccent()
        Host.MACOS -> macAccent()
        Host.LINUX -> runCatching(linuxRead).getOrNull()
        Host.OTHER -> null
    }

    /** Windows stores the UISettings user accent as AABBGGRR in the DWM AccentColor value. */
    internal fun windowsArgb(value: Int): Int = 0xFF000000.toInt() or
        ((value and 0x000000FF) shl 16) or (value and 0x0000FF00) or ((value ushr 16) and 0xFF)

    /** Portal returns a (ddd) tuple of normalized sRGB components, optionally wrapped in one or more Variants. */
    internal fun linuxArgb(value: Any?): Int? {
        var unwrapped = value
        while (unwrapped is Variant<*>) unwrapped = unwrapped.value
        val parts = when (unwrapped) {
            is List<*> -> unwrapped
            is Array<*> -> unwrapped.toList()
            is Container -> unwrapped.parameters.toList()
            else -> return null
        }
        if (parts.size != 3) return null
        val rgb = parts.map { part ->
            var component = part
            while (component is Variant<*>) component = component.value
            val number = (component as? Number)?.toDouble() ?: return null
            if (!number.isFinite() || number !in 0.0..1.0) return null
            (number * 255.0 + 0.5).toInt()
        }
        return (0xFF shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
    }

    private fun windowsAccent(): Int? = runCatching {
        val value = Advapi32Util.registryGetIntValue(
            WinReg.HKEY_CURRENT_USER,
            "Software\\Microsoft\\Windows\\DWM",
            "AccentColor",
        )
        windowsArgb(value)
    }.getOrNull()

    /** NSColor.controlAccentColor, converted to sRGB before reading components through Objective-C runtime. */
    private fun macAccent(): Int? = runCatching {
        val objc = NativeLibrary.getInstance("objc")
        fun selector(name: String) = objc.getFunction("sel_registerName").invokePointer(arrayOf(name))
        val getClass = objc.getFunction("objc_getClass")
        val send = objc.getFunction("objc_msgSend")
        val nsColor = getClass.invokePointer(arrayOf("NSColor"))
        val colorSpace = getClass.invokePointer(arrayOf("NSColorSpace"))
        val control = send.invokePointer(arrayOf(nsColor, selector("controlAccentColor")))
        val srgbSpace = send.invokePointer(arrayOf(colorSpace, selector("sRGBColorSpace")))
        val rgbColor = send.invokePointer(arrayOf(control, selector("colorUsingColorSpace:"), srgbSpace))
        if (Pointer.nativeValue(control) == 0L || Pointer.nativeValue(srgbSpace) == 0L || Pointer.nativeValue(rgbColor) == 0L) {
            return@runCatching null
        }
        // Keep JNA's direct native buffers live through objc_msgSend.
        val components = Array(4) { com.sun.jna.Memory(java.lang.Double.BYTES.toLong()) }
        val found = send.invokeInt(arrayOf(
            rgbColor, selector("getRed:green:blue:alpha:"),
            components[0], components[1], components[2], components[3],
        ))
        if (found == 0) return@runCatching null
        val rgb = components.take(3).map { it.getDouble(0) }
        if (rgb.any { !it.isFinite() || it !in 0.0..1.0 }) return@runCatching null
        0xFF000000.toInt() or ((rgb[0] * 255 + .5).toInt() shl 16) or
            ((rgb[1] * 255 + .5).toInt() shl 8) or (rgb[2] * 255 + .5).toInt()
    }.getOrNull()

    // JNA's Memory backing has to stay live through objc_msgSend; use four direct native double buffers.
    internal fun linuxAccent(): Int? {
        if (System.getProperty("os.name") != "Linux") return null
        return runCatching {
            val builder = DBusConnectionBuilder.forSessionBus()
            builder.withShared(false).transportConfig().withTimeout(1_500)
            builder.build().use { bus ->
                val daemon = bus.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java)
                val name = "org.freedesktop.portal.Desktop"
                val owner = try { daemon.GetNameOwner(name) } catch (_: Exception) {
                    try { daemon.StartServiceByName(name, org.freedesktop.dbus.types.UInt32(0)); daemon.GetNameOwner(name) }
                    catch (_: Exception) { return@use null }
                }
                val portal = bus.getRemoteObject(owner, "/org/freedesktop/portal/desktop", AccentSettingsPortal::class.java)
                linuxArgb(portal.Read("org.freedesktop.appearance", "accent-color"))
            }
        }.getOrNull()
    }
}
