package com.nuvio.app.features.autosync

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

private const val ACTIVITY_MAX_CUE_DURATION_MS = 20_000L
private const val ACTIVITY_MAX_TIMELINE_MS = 8L * 60L * 60L * 1_000L
private const val ACTIVITY_MIN_SCALE = 0.94
private const val ACTIVITY_MAX_SCALE = 1.06

internal class ActivityTimeline(
    val packed: LongArray,
    val prefix: IntArray,
    val firstActive: Int,
    val lastActive: Int,
) {
    val scoring = ActivityScoreTimeline(packed, prefix, firstActive, lastActive)
    val lastBin: Int get() = prefix.size - 2
}

internal inline fun buildActivityTimelineKotlin(
    cueCount: Int,
    scale: Double,
    binMs: Long,
    startAt: (Int) -> Long,
    endAt: (Int) -> Long,
): ActivityTimeline? {
    if (!scale.isFinite() || scale !in ACTIVITY_MIN_SCALE..ACTIVITY_MAX_SCALE) return null
    if (cueCount == 0 || binMs <= 0L) return null

    val scaled = ArrayList<Pair<Long, Long>>(cueCount)
    var maxEndMs = 0L
    for (index in 0 until cueCount) {
        val safeStart = startAt(index).coerceAtLeast(0L)
        val safeEnd = endAt(index)
            .coerceAtLeast(safeStart + 1L)
            .coerceAtMost(safeStart + ACTIVITY_MAX_CUE_DURATION_MS)
        val start = (safeStart * scale).roundToLong().coerceAtLeast(0L)
        val end = (safeEnd * scale).roundToLong().coerceAtLeast(start + 1L)
        if (end > ACTIVITY_MAX_TIMELINE_MS) return null
        scaled += start to end
        maxEndMs = max(maxEndMs, end)
    }

    val binCount = max(1, ceil((maxEndMs + 1L).toDouble() / binMs.toDouble()).toInt())
    val bins = BooleanArray(binCount)
    for ((start, end) in scaled) {
        val first = (start / binMs).toInt().coerceIn(0, binCount - 1)
        val lastExclusive = ceil(end.toDouble() / binMs.toDouble())
            .toInt()
            .coerceIn(first + 1, binCount)
        for (index in first until lastExclusive) bins[index] = true
    }

    val prefix = IntArray(binCount + 1)
    val packed = LongArray((binCount + 63) ushr 6)
    var firstActive = -1
    var lastActive = -1
    for (index in bins.indices) {
        if (bins[index]) {
            if (firstActive < 0) firstActive = index
            lastActive = index
            packed[index ushr 6] = packed[index ushr 6] or (1L shl (index and 63))
            prefix[index + 1] = prefix[index] + 1
        } else {
            prefix[index + 1] = prefix[index]
        }
    }
    if (firstActive < 0) return null
    return ActivityTimeline(packed, prefix, firstActive, lastActive)
}

fun activityTimelineForParity(intervals: String, scaleText: String, binMs: Long): List<String> {
    val scale = scaleText.toDoubleOrNull() ?: return emptyList()
    val rows = intervals.split(';')
    if (rows.size > 2_048 || binMs !in 100L..86_400_000L) return emptyList()
    val values = rows.map { row ->
        val fields = row.split(':')
        if (fields.size != 2) return emptyList()
        val start = fields[0].toLongOrNull() ?: return emptyList()
        val end = fields[1].toLongOrNull() ?: return emptyList()
        if (start > 100_000_000L) return emptyList()
        start to end
    }
    val timeline = buildActivityTimelineKotlin(values.size, scale, binMs, { values[it].first }, { values[it].second })
        ?: return emptyList()
    return listOf(timeline.firstActive.toString(), timeline.lastActive.toString(),
        timeline.packed.joinToString(","), timeline.prefix.joinToString(","))
}

fun preparedUnitActivityForParity(intervals: String): List<String> {
    val rows = intervals.split(';')
    if (rows.size !in 4..2_048) return emptyList()
    val starts = LongArray(rows.size) { index ->
        val start = rows[index].substringBefore(':').toLongOrNull() ?: return emptyList()
        start.coerceAtLeast(0L)
    }
    val coarse = activityTimelineForParity(intervals, "1.0", 500)
    if (coarse.isEmpty()) return emptyList()
    val fine = activityTimelineForParity(intervals, "1.0", 100)
    if (fine.isEmpty()) return emptyList()
    starts.sort()
    return coarse + fine + starts.joinToString(",")
}
