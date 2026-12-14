package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun buildCueMatchCentersForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    targetEnd: Double,
): IntArray? {
    if (System.getProperty("nuvio.autosync.centers.rust") != "on") return null
    return DesktopCueMatchCenters.build(referenceStarts, targetStarts, targetEnd)
}

internal object DesktopCueMatchCenters {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_cue_centers")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun build(
        referenceStarts: DoubleArray,
        targetStarts: DoubleArray,
        targetEnd: Double,
    ): IntArray? {
        if (!available) return null
        return try {
            buildNative(referenceStarts, targetStarts, targetEnd)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun buildNative(
        referenceStarts: DoubleArray,
        targetStarts: DoubleArray,
        targetEnd: Double,
    ): IntArray?
}

internal fun verifyCueMatchCentersPilot() {
    val reference = longArrayOf(0, 150, 150, 250, 340)
    val starts = doubleArrayOf(-2.0, 149.5, 150.5, 50.0)
    val end = 400.0
    val before = System.nanoTime()
    val result = buildCueMatchCentersForPlatform(DoubleArray(reference.size) { reference[it].toDouble() }, starts, end)
    val expected = cueMatchCentersKotlin(reference.size, { reference[it] }, starts, end)
    check(expected.contentEquals(intArrayOf(0, 1, 3, 1, 5)))
    if (result != null) {
        check(result.contentEquals(expected))
        check(buildCueMatchCentersForPlatform(doubleArrayOf(Long.MAX_VALUE.toDouble()), starts, end) == null)
    }
    WindowsPilot.record("CueMatchCenters", when {
        result != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
