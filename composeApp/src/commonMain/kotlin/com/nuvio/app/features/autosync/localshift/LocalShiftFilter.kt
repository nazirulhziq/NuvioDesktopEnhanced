package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Replace shifts more than 250 ms from the median of the surrounding matched groups.
internal fun filterLocalShiftsKotlin(shifts: LongArray): LongArray {
    val radius = 3
    val windowSize = radius * 2 + 1
    if (shifts.size < windowSize) return shifts

    val window = LongArray(windowSize)
    return LongArray(shifts.size) { index ->
        val from = max(0, index - radius)
        val to = min(shifts.lastIndex, index + radius)
        val count = to - from + 1
        shifts.copyInto(window, 0, from, to + 1)
        window.sort(0, count)
        val median = window[count / 2]
        if (abs(shifts[index] - median) <= 250L) shifts[index] else median
    }
}

fun localShiftsForParity(raw: String): List<String> =
    filterLocalShiftsKotlin(raw.split(',').mapNotNull { it.toLongOrNull() }.toLongArray())
        .map { it.toString() }
