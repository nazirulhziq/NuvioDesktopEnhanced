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

private const val MIN_PAIRED_ACTIVITY_CUES = 768

internal actual fun prepareUnitActivityForPlatform(
    cues: List<SubtitleSyncCue>,
): AutoSyncTimelineRetimer.PreparedActivity? {
    if (cues.size < MIN_PAIRED_ACTIVITY_CUES ||
        System.getProperty("nuvio.autosync.timeline.rust") != "on" ||
        System.getProperty("nuvio.autosync.unitactivity.rust") != "on"
    ) return null
    return DesktopActivityTimeline.prepare(cues)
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
        return try {
            buildNative(pack(cues), scale, binMs)
        } catch (_: LinkageError) {
            null
        }
    }

    fun prepare(cues: List<SubtitleSyncCue>): AutoSyncTimelineRetimer.PreparedActivity? {
        if (!available || cues.size !in 4..32_000) return null
        return try {
            prepareNative(pack(cues))
        } catch (_: LinkageError) {
            null
        }
    }

    private fun pack(cues: List<SubtitleSyncCue>): LongArray {
        val endpoints = LongArray(cues.size * 2)
        cues.forEachIndexed { index, cue ->
            endpoints[index * 2] = cue.startTimeMs
            endpoints[index * 2 + 1] = cue.endTimeMs
        }
        return endpoints
    }

    @JvmStatic
    private external fun prepareNative(endpoints: LongArray): AutoSyncTimelineRetimer.PreparedActivity?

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

internal fun verifyUnitActivityPilot() {
    val cues = listOf(
        SubtitleSyncCue(6_300, 6_500, ""),
        SubtitleSyncCue(-30, -10, ""),
        SubtitleSyncCue(6_300, 6_350, ""),
        SubtitleSyncCue(500, 600, ""),
    ) + List(MIN_PAIRED_ACTIVITY_CUES - 4) { index ->
        val start = 10_000L + index * 500L
        SubtitleSyncCue(start, start + 210, "")
    }
    val before = System.nanoTime()
    val actual = prepareUnitActivityForPlatform(cues)
    val prepared = actual ?: checkNotNull(AutoSyncTimelineRetimer.prepareUnitActivity(cues))
    for ((bin, timeline) in listOf(500L to prepared.coarse, 100L to prepared.fine)) {
        val expected = checkNotNull(buildActivityTimelineKotlin(cues.size, 1.0, bin, { cues[it].startTimeMs }, { cues[it].endTimeMs }))
        check(timeline.packed.contentEquals(expected.packed) && timeline.prefix.contentEquals(expected.prefix))
        check(timeline.firstActive == expected.firstActive && timeline.lastActive == expected.lastActive)
    }
    check(prepared.starts.contentEquals(cues.map { it.startTimeMs.coerceAtLeast(0L) }.sorted().toLongArray()))
    WindowsPilot.record("UnitActivity", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
