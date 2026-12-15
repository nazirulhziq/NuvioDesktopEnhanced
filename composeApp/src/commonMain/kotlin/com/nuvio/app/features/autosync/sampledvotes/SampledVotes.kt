package com.nuvio.app.features.autosync

import kotlin.math.roundToLong

internal const val SAMPLED_HISTOGRAM_BIN_MS = 250L
private const val MAX_OFFSET_MS = 180_000L

internal inline fun visitSampledVotesKotlin(reference: LongArray, target: LongArray, vote: (Long) -> Unit) {
    for (referenceMs in reference) {
        val minimum = referenceMs - MAX_OFFSET_MS
        val maximum = referenceMs + MAX_OFFSET_MS
        var low = 0
        var high = target.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (target[mid] < minimum) low = mid + 1 else high = mid
        }
        var index = low
        while (index < target.size && target[index] <= maximum) {
            val offset = referenceMs - target[index]
            vote((offset.toDouble() / SAMPLED_HISTOGRAM_BIN_MS).roundToLong())
            index++
        }
    }
}

fun sampledVotesForParity(reference: String, target: String): List<String> {
    fun parse(raw: String) = raw.split(',').mapNotNull { it.toLongOrNull() }.toLongArray().apply { sort() }
    val references = parse(reference)
    if (references.any { it !in (Long.MIN_VALUE + MAX_OFFSET_MS)..(Long.MAX_VALUE - MAX_OFFSET_MS) }) {
        return emptyList()
    }
    val counts = linkedMapOf<Long, Int>()
    visitSampledVotesKotlin(references, parse(target)) { bin -> counts[bin] = (counts[bin] ?: 0) + 1 }
    return counts.map { (bin, count) -> "$bin:$count" }
}
