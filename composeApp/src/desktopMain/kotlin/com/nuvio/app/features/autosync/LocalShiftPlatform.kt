package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun filterLocalShiftsForPlatform(shifts: LongArray): LongArray? {
    if (shifts.size < 7 || System.getProperty("nuvio.autosync.localshift.rust") != "on") return null
    return DesktopLocalShiftFilter.filter(shifts)
}

internal object DesktopLocalShiftFilter {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_local_shift")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun filter(shifts: LongArray): LongArray? {
        if (!available) return null
        return try {
            filterNative(shifts)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun filterNative(shifts: LongArray): LongArray?
}

internal fun verifyLocalShiftPilot() {
    val shifts = longArrayOf(10, 11, 12, 800, 13, 14, 15, 16)
    val before = System.nanoTime()
    val native = filterLocalShiftsForPlatform(shifts)
    val expected = filterLocalShiftsKotlin(shifts)
    check(expected[3] == 13L)
    if (native != null) check(native.contentEquals(expected))
    WindowsPilot.record("LocalShiftFilter", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
