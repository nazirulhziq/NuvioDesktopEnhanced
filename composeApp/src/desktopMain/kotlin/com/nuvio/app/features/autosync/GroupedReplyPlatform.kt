package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun refineGroupedReplyForPlatform(
    reference: List<SubtitleSyncCue>,
    target: List<SubtitleSyncCue>,
    result: AutoSyncTimelineRetimeResult,
    estimated: Set<Long>,
    cancellationCheck: (() -> Unit)?,
): AutoSyncTimelineRetimeResult? {
    if (System.getProperty("nuvio.autosync.groupedreply.rust") != "on") return null
    return DesktopGroupedReply.refine(reference, target, result, estimated, cancellationCheck)
}

internal object DesktopGroupedReply {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_grouped_reply")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun refine(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        result: AutoSyncTimelineRetimeResult,
        estimated: Set<Long>,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult? {
        if (!available) return null
        if (!result.confident || result.twoToTwoGroups == 0 || result.cues.size != target.size) return result
        if (reference.size > 20_000 || target.size > 20_000 || result.groups.size > 20_000 || estimated.size > 20_000) return null
        if (!result.alignmentScale.isFinite() || !result.alignmentInterceptMs.isFinite()) return null
        val sizes = intArrayOf(reference.size * 2, target.size * 2, result.cues.size * 4, result.groups.size * 4)
        val input = LongArray(sizes.sum() + estimated.size)
        var cursor = 0
        for (cues in listOf(reference, target)) {
            for ((index, cue) in cues.withIndex()) {
                if ((index and 0xff) == 0) cancellationCheck?.invoke()
                input[cursor++] = cue.startTimeMs
                input[cursor++] = cue.endTimeMs
            }
        }
        for ((index, cue) in result.cues.withIndex()) {
            if ((index and 0xff) == 0) cancellationCheck?.invoke()
            input[cursor++] = cue.originalStartTimeMs
            input[cursor++] = cue.originalEndTimeMs
            input[cursor++] = cue.startTimeMs
            input[cursor++] = cue.endTimeMs
        }
        for ((index, group) in result.groups.withIndex()) {
            if ((index and 0xff) == 0) cancellationCheck?.invoke()
            input[cursor++] = group.referenceStartIndex.toLong()
            input[cursor++] = group.referenceCount.toLong()
            input[cursor++] = group.targetStartIndex.toLong()
            input[cursor++] = group.targetCount.toLong()
        }
        for (start in estimated) input[cursor++] = start

        cancellationCheck?.invoke()
        val changes = try {
            refineNative(input, sizes, result.alignmentScale, result.alignmentInterceptMs)
        } catch (_: LinkageError) {
            null
        } ?: return null
        cancellationCheck?.invoke()
        if (changes.isEmpty()) return result
        if (changes.size % 2 != 0) return null
        val cues = result.cues.toMutableList()
        for (index in changes.indices step 2) {
            val position = changes[index]
            if (position !in 0L..cues.lastIndex.toLong()) return null
            val start = changes[index + 1]
            val cue = cues[position.toInt()]
            if (start < 0 || start >= cue.endTimeMs) return null
            cues[position.toInt()] = cue.copy(startTimeMs = start)
        }
        return result.copy(cues = cues)
    }

    @JvmStatic
    private external fun refineNative(values: LongArray, sizes: IntArray, scale: Double, intercept: Double): LongArray?
}

internal fun verifyGroupedReplyPilot() {
    val before = System.nanoTime()
    val reference = listOf(SubtitleSyncCue(0, 700, ""), SubtitleSyncCue(1800, 3150, ""), SubtitleSyncCue(4500, 6400, ""), SubtitleSyncCue(8000, 9400, ""))
    val target = listOf(SubtitleSyncCue(0, 700, ""), SubtitleSyncCue(1800, 3000, ""), SubtitleSyncCue(3500, 6400, ""), SubtitleSyncCue(8000, 9400, ""))
    val cues = listOf(AutoSyncRetimedCue(0, 700, 0, 700), AutoSyncRetimedCue(1800, 3000, 1800, 3150),
        AutoSyncRetimedCue(3500, 6400, 3800, 6400), AutoSyncRetimedCue(8000, 9400, 8000, 9400))
    val groups = listOf(AutoSyncCueGroup(0, 1, 0, 1, 0.0), AutoSyncCueGroup(1, 2, 1, 2, 0.0), AutoSyncCueGroup(3, 1, 3, 1, 0.0))
    val result = AutoSyncTimelineRetimeResult(
        cues, groups, 1.0, 1.0, 0, 0, 0, 0.0, 2, 0, 0, 0, 0, 1, confident = true,
    )
    val expected = refineGroupedReplyTimingKotlin(reference, target, result, emptySet(), null)
    check(expected.cues[2].startTimeMs == 4500L)
    val enabled = WindowsPilot.engine == "Rust"
    val actual = if (enabled) DesktopGroupedReply.refine(reference, target, result, emptySet(), null) else null
    if (actual != null) check(actual == expected)
    WindowsPilot.record("GroupedReply", when {
        actual != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
