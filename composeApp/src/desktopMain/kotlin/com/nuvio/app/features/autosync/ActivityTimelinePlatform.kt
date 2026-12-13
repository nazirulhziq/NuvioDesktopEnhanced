package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun buildActivityTimelineForPlatform(
    cues: List<SubtitleSyncCue>,
    scale: Double,
    binMs: Long,
): ActivityTimeline? {
    if (System.getProperty("nuvio.autosync.timeline.rust") != "on") return null
    return DesktopActivityTimeline.build(cues, scale, binMs)
}

internal object DesktopActivityTimeline {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_timeline")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun build(cues: List<SubtitleSyncCue>, scale: Double, binMs: Long): ActivityTimeline? {
        if (!available || cues.size !in 1..32_000) return null
        val endpoints = LongArray(cues.size * 2)
        cues.forEachIndexed { index, cue ->
            endpoints[index * 2] = cue.startTimeMs
            endpoints[index * 2 + 1] = cue.endTimeMs
        }
        return try {
            buildNative(endpoints, scale, binMs)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun buildNative(endpoints: LongArray, scale: Double, binMs: Long): ActivityTimeline?
}

internal fun verifyActivityTimelinePilot() {
    val cues = listOf(SubtitleSyncCue(0, 101, ""), SubtitleSyncCue(6_390, 12_901, ""), SubtitleSyncCue(25_000, 24_000, ""))
    val before = System.nanoTime()
    val actual = buildActivityTimelineForPlatform(cues, 1.05, 100)
    val expected = checkNotNull(buildActivityTimelineKotlin(cues.size, 1.05, 100, { cues[it].startTimeMs }, { cues[it].endTimeMs }))
    if (actual != null) {
        check(actual.packed.contentEquals(expected.packed) && actual.prefix.contentEquals(expected.prefix))
        check(actual.firstActive == expected.firstActive && actual.lastActive == expected.lastActive)
    }
    val backend = when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }
    WindowsPilot.record("ActivityTimeline", backend, before)
}
