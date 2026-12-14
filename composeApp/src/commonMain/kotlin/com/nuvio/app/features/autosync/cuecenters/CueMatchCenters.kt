package com.nuvio.app.features.autosync

import kotlin.math.roundToLong

internal inline fun cueMatchCentersKotlin(
    referenceSize: Int,
    referenceStart: (Int) -> Long,
    targetStarts: DoubleArray,
    targetEnd: Double,
): IntArray = IntArray(targetStarts.size + 1) { index ->
    val timeMs = (if (index == targetStarts.size) targetEnd else targetStarts[index])
        .roundToLong().coerceAtLeast(0L)
    var low = 0
    var high = referenceSize
    while (low < high) {
        val mid = (low + high) ushr 1
        if (referenceStart(mid) < timeMs) {
            low = mid + 1
        } else {
            high = mid
        }
    }
    low
}

// Keep the parity adapter independent of the player and the JNI library.
fun cueCentersForParity(reference: String, target: String, end: Long): List<Int> {
    val referenceStarts = reference.split(',').mapNotNull { it.toLongOrNull() }
    val targetStarts = target.split(',').mapNotNull { it.toLongOrNull()?.let { value -> value.toDouble() / 2.0 } }.toDoubleArray()
    return cueMatchCentersKotlin(referenceStarts.size, { referenceStarts[it] }, targetStarts, end.toDouble()).toList()
}
