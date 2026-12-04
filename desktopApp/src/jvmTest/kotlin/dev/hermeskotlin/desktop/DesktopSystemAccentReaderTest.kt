package dev.hermeskotlin.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.freedesktop.dbus.types.Variant

class DesktopSystemAccentReaderTest {
    @Test
    fun windowsDwmColorIsConvertedFromAbgrToArgb() {
        assertEquals(0xFF123456.toInt(), DesktopSystemAccentReader.windowsArgb(0xFF563412.toInt()))
    }

    @Test
    fun linuxPortalTupleIsUnwrappedAndRoundedToEightBitSrgb() {
        assertEquals(
            0xFF8040FF.toInt(),
            DesktopSystemAccentReader.linuxArgb(Variant(Variant(arrayOf(0.5, 0.25, 1.0), "(ddd)"))),
        )
        assertNull(DesktopSystemAccentReader.linuxArgb(listOf(1.5, 0.0, 0.0)))
        assertNull(DesktopSystemAccentReader.linuxArgb(listOf(0.1, 0.2)))
        assertNull(DesktopSystemAccentReader.linuxArgb("not a color"))
    }

    @Test
    fun dispatchOnlyQueriesLinuxOnLinuxAndUnavailablePlatformsStayUnavailable() {
        var reads = 0
        assertEquals(0xFF112233.toInt(), DesktopSystemAccentReader.read("Linux", { reads++; 0xFF112233.toInt() }))
        assertEquals(1, reads)
        assertNull(DesktopSystemAccentReader.read("FreeBSD", { reads++; 0xFF112233.toInt() }))
        assertEquals(1, reads)
        assertNull(DesktopSystemAccentReader.read("Linux", { null }))
    }

    @Test
    fun dispatchRecognizesEachSupportedDesktopHost() {
        assertEquals(DesktopSystemAccentReader.Host.WINDOWS, DesktopSystemAccentReader.host("Windows 11"))
        assertEquals(DesktopSystemAccentReader.Host.MACOS, DesktopSystemAccentReader.host("Mac OS X"))
        assertEquals(DesktopSystemAccentReader.Host.MACOS, DesktopSystemAccentReader.host("Darwin"))
        assertEquals(DesktopSystemAccentReader.Host.LINUX, DesktopSystemAccentReader.host("Linux"))
        assertEquals(DesktopSystemAccentReader.Host.OTHER, DesktopSystemAccentReader.host("FreeBSD"))
    }

    @Test
    fun livePortalReadIsBoundedAndReturnsEitherAColorOrUnavailable() {
        val value = DesktopSystemAccentReader.linuxAccent()
        assertTrue(value == null || value ushr 24 == 0xFF)
    }
}
