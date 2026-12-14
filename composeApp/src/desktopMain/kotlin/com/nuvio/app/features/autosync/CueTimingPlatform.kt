package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun applyCueTimingForPlatform(
    original: LongArray,
    scale: Double,
    interceptMs: Double,
    anchors: LongArray,
): List<AutoSyncRetimedCue>? {
    if (System.getProperty("nuvio.autosync.timing.rust") != "on" ||
        System.getProperty("nuvio.autosync.localshift.rust") != "on"
    ) return null
    return DesktopCueTimingApplication.apply(original, scale, interceptMs, anchors)
}

internal object DesktopCueTimingApplication {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_timing_application")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun apply(
        original: LongArray,
        scale: Double,
        interceptMs: Double,
        anchors: LongArray,
    ): List<AutoSyncRetimedCue>? {
        if (!available) return null
        val output = try {
            applyAnchoredNative(original, scale, interceptMs, anchors)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (output.size != original.size) return null
        return List(original.size / 2) { index ->
            val base = index * 2
            AutoSyncRetimedCue(original[base], original[base + 1], output[base], output[base + 1])
        }
    }

    @JvmStatic
    private external fun applyAnchoredNative(
        original: LongArray,
        scale: Double,
        interceptMs: Double,
        anchors: LongArray,
    ): LongArray?
}

internal fun verifyCueTimingApplicationPilot() {
    val original = longArrayOf(0, 20, 12, 30, 35, 50)
    val starts = doubleArrayOf(0.0, 12.0, 35.0)
    val ends = doubleArrayOf(20.0, 30.0, 50.0)
    val anchors = longArrayOf(1, 1, 14)
    val before = System.nanoTime()
    val native = applyCueTimingForPlatform(original, 1.0, 0.0, longArrayOf(1, 1, 26))
    val kotlin = applyCueTimingKotlin(original, starts, ends, anchors)
    check(kotlin[1] == AutoSyncRetimedCue(12, 30, 26, 35))
    if (native != null) check(native == kotlin)
    WindowsPilot.record("CueTimingApplication", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
