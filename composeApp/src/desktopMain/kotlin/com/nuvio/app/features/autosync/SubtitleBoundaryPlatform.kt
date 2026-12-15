package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun mapSubtitleBoundariesForPlatform(
    timeline: AutoSyncTimelineRetimeResult, queries: LongArray,
): LongArray? {
    if (System.getProperty("nuvio.autosync.textboundaries.rust") != "on") return null
    return DesktopSubtitleBoundaries.map(timeline, queries)
}

internal object DesktopSubtitleBoundaries {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_text_boundaries")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun map(timeline: AutoSyncTimelineRetimeResult, queries: LongArray): LongArray? {
        if (!available || queries.size > 400_000 || timeline.cues.size > 100_000) return null
        val bounds = LongArray(timeline.cues.size * 4)
        timeline.cues.forEachIndexed { index, cue ->
            val start = index * 4
            bounds[start] = cue.originalStartTimeMs
            bounds[start + 1] = cue.originalEndTimeMs
            bounds[start + 2] = cue.startTimeMs
            bounds[start + 3] = cue.endTimeMs
        }
        return try {
            mapNative(bounds, queries, timeline.alignmentScale, timeline.alignmentInterceptMs)
                ?.takeIf { it.size == queries.size }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun mapNative(bounds: LongArray, queries: LongArray, scale: Double, intercept: Double): LongArray?
}

internal fun verifyTextBoundariesPilot() {
    val bounds = longArrayOf(1_000, 1_300, 75, 145, 1_000, 1_300, 95, 165)
    val queries = longArrayOf(1_000, 1_300, 400, 2_000)
    val timeline = AutoSyncTimelineRetimeResult(
        cues = List(2) { index -> val i = index * 4; AutoSyncRetimedCue(bounds[i], bounds[i+1], bounds[i+2], bounds[i+3]) },
        groups = emptyList(), targetCoverage = 1.0, referenceCoverage = 1.0, skippedTargetCues = 0,
        skippedReferenceCues = 0, longestTargetSkipRun = 0, averageGroupCost = 0.0,
        oneToOneGroups = 2, oneToTwoGroups = 0, twoToOneGroups = 0, oneToThreeGroups = 0,
        threeToOneGroups = 0, twoToTwoGroups = 0, confident = true, alignmentInterceptMs = 25.0,
    )
    val before = System.nanoTime()
    val native = mapSubtitleBoundariesForPlatform(timeline, queries)
    val expected = mapSubtitleBoundaryQueriesKotlin(2, { i,k -> bounds[i*4+k] }, { i,k -> bounds[i*4+2+k] }, queries, 1.0, 25.0)
    check(expected.contentEquals(longArrayOf(75, 145, 425, 2_025)))
    if (native != null) check(native.contentEquals(expected))
    WindowsPilot.record("TextBoundaries", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
