package com.nuvio.app.features.autosync

import kotlin.math.roundToLong

internal data class AutoSyncRetimedCue(
    val originalStartTimeMs: Long,
    val originalEndTimeMs: Long,
    val startTimeMs: Long,
    val endTimeMs: Long,
)

internal fun applyCueTimingKotlin(
    original: LongArray,
    starts: DoubleArray,
    ends: DoubleArray,
    anchors: LongArray,
): List<AutoSyncRetimedCue> {
    val output = MutableList(starts.size) { index ->
        val start = starts[index].roundToLong().coerceAtLeast(0L)
        val end = ends[index].roundToLong().coerceAtLeast(0L).coerceAtLeast(start + 1L)
        AutoSyncRetimedCue(original[index * 2], original[index * 2 + 1], start, end)
    }

    for (anchor in anchors.indices step 3) {
        val first = anchors[anchor].toInt()
        val count = anchors[anchor + 1].toInt()
        val shift = anchors[anchor + 2]
        for (index in first until first + count) {
            val cue = output[index]
            val duration = (cue.endTimeMs - cue.startTimeMs).coerceAtLeast(1L)
            val start = (cue.startTimeMs + shift).coerceAtLeast(0L)
            output[index] = cue.copy(startTimeMs = start, endTimeMs = start + duration)
        }
    }

    for (index in output.indices) {
        val previousStart = output.getOrNull(index - 1)?.startTimeMs ?: Long.MIN_VALUE
        val cue = output[index]
        val start = maxOf(cue.startTimeMs, previousStart)
        val end = maxOf(cue.endTimeMs, start + 1L)
        if (start != cue.startTimeMs || end != cue.endTimeMs) {
            output[index] = cue.copy(startTimeMs = start, endTimeMs = end)
        }
    }

    for (index in 0 until output.lastIndex) {
        val cue = output[index]
        val next = output[index + 1]
        if (cue.originalEndTimeMs <= next.originalStartTimeMs &&
            cue.endTimeMs > next.startTimeMs && next.startTimeMs > cue.startTimeMs
        ) {
            output[index] = cue.copy(endTimeMs = next.startTimeMs)
        }
    }
    return output
}

fun cueTimingForParity(originalText: String, transformedText: String, anchorText: String): List<String> {
    fun numbers(text: String) = text.split(',').mapNotNull { it.toLongOrNull() }.toLongArray()
    val original = numbers(originalText)
    val transformed = numbers(transformedText)
    val anchors = numbers(anchorText)
    if (original.size != transformed.size || original.size % 2 != 0 || anchors.size % 3 != 0) return emptyList()
    val size = original.size / 2
    var groupEnd = 0L
    for (anchor in anchors.indices step 3) {
        val first = anchors[anchor]
        val count = anchors[anchor + 1]
        if (count !in 1L..3L || first < groupEnd || first > size.toLong() - count) return emptyList()
        groupEnd = first + count
    }
    return applyCueTimingKotlin(
        original,
        DoubleArray(size) { transformed[it * 2].toDouble() / 2 },
        DoubleArray(size) { transformed[it * 2 + 1].toDouble() / 2 },
        anchors,
    ).flatMap { listOf(it.startTimeMs.toString(), it.endTimeMs.toString()) }
}
