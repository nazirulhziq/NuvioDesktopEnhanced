package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun delayConfidenceFlagsForPlatform(input: LongArray): Int? =
    if (System.getProperty("nuvio.autosync.delayfinalization.rust") == "on") DesktopDelayFinalization.flags(input) else null

internal actual fun applyUniformDelayForPlatform(cues: List<SubtitleSyncCue>, offsetMs: Long): List<AutoSyncRetimedCue>? =
    if (System.getProperty("nuvio.autosync.delayfinalization.rust") == "on") DesktopDelayFinalization.apply(cues, offsetMs) else null

internal object DesktopDelayFinalization {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_delay_finalization")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun flags(input: LongArray): Int? {
        if (!available) return null
        return try {
            confidenceNative(input).takeIf { it in 0..127 }?.toInt()
        } catch (_: LinkageError) {
            null
        }
    }

    fun apply(cues: List<SubtitleSyncCue>, offsetMs: Long): List<AutoSyncRetimedCue>? {
        if (!available || cues.size > 40_000) return null
        val intervals = LongArray(cues.size * 2)
        for ((index, cue) in cues.withIndex()) {
            intervals[index * 2] = cue.startTimeMs
            intervals[index * 2 + 1] = cue.endTimeMs
        }
        val shifted = try {
            shiftNative(intervals, offsetMs)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (shifted.size != intervals.size) return null
        return List(cues.size) { index ->
            val slot = index * 2
            AutoSyncRetimedCue(intervals[slot], intervals[slot + 1], shifted[slot], shifted[slot + 1])
        }
    }

    @JvmStatic
    private external fun shiftNative(values: LongArray, offset: Long): LongArray?

    @JvmStatic
    private external fun confidenceNative(input: LongArray): Long
}

internal fun verifyDelayFinalizationPilot() {
    val before = System.nanoTime()
    val cues = listOf(SubtitleSyncCue(100, 600, ""), SubtitleSyncCue(5, 50, ""))
    val expected = listOf(AutoSyncRetimedCue(100, 600, 0, 500), AutoSyncRetimedCue(5, 50, 0, 1))
    val input = longArrayOf(30, 2, 13, 0, 1, 1, 3, 0.92.toBits(), 0.5.toBits(), 0.6.toBits(), 0L, 0.59.toBits())
    check(finalConfidenceFlagsKotlin(30, 2, 13, false, true, true, 3, 0.92, 0.5, 0.60, 0.0, 0.59) == FINAL_IGNORE_LOCAL_SKIP)
    val enabled = WindowsPilot.engine == "Rust"
    val shifted = if (enabled) DesktopDelayFinalization.apply(cues, -100) else null
    val flags = if (enabled) DesktopDelayFinalization.flags(input) else null
    if (shifted != null && flags != null) check(shifted == expected && flags == FINAL_IGNORE_LOCAL_SKIP)
    WindowsPilot.record("DelayFinalization", when {
        shifted != null && flags != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
