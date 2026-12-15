package com.nuvio.app.features.autosync

import kotlin.math.abs

internal const val SAMPLED_DISTINCT_OFFSET_MS = 3_000L
internal const val SAMPLED_MAX_CANDIDATES = 12
private const val MATCH_TOLERANCE_MS = 1_250L

internal data class SampledCandidateSelection(
    val offsetMs: Long,
    val matches: Int,
    val score: Double,
    val segments: Int,
    val margin: Double,
)

internal fun selectSampledCandidateKotlin(
    reference: LongArray, target: LongArray, seeds: LongArray,
): SampledCandidateSelection? {
    if (reference.isEmpty()) return null
    val candidates = seeds.map { evaluate(it, reference, target) }.sortedByDescending { it.score }
    val best = candidates.firstOrNull() ?: return null
    val second = candidates.firstOrNull { abs(it.offsetMs - best.offsetMs) >= SAMPLED_DISTINCT_OFFSET_MS }
    return best.copy(margin = best.score - (second?.score ?: 0.0))
}

private fun evaluate(seed: Long, reference: LongArray, target: LongArray): SampledCandidateSelection {
    val initial = match(seed, reference, target)
    if (initial.isEmpty()) return SampledCandidateSelection(seed, 0, 0.0, 0, 0.0)
    val shifts = initial.map { it.first - it.second }.sorted()
    val offset = shifts[shifts.size / 2]
    val matches = match(offset, reference, target)
    val first = reference.first()
    val span = (reference.last() - first).coerceAtLeast(1L)
    val segments = matches.map { ((it.first - first) * 3L / (span + 1L)).toInt().coerceIn(0, 2) }.distinct().size
    return SampledCandidateSelection(offset, matches.size, matches.size.toDouble() / reference.size, segments, 0.0)
}

private fun match(offsetMs: Long, reference: LongArray, target: LongArray): List<Pair<Long, Long>> {
    val matches = ArrayList<Pair<Long, Long>>()
    var minimumTargetIndex = 0
    for (referenceMs in reference) {
        val expectedTargetMs = referenceMs - offsetMs
        var index = target.sampledLowerBound(expectedTargetMs - MATCH_TOLERANCE_MS).coerceAtLeast(minimumTargetIndex)
        var bestIndex = -1
        var bestResidual = Long.MAX_VALUE
        while (index < target.size && target[index] <= expectedTargetMs + MATCH_TOLERANCE_MS) {
            val residual = abs((target[index] + offsetMs) - referenceMs)
            if (residual < bestResidual) {
                bestResidual = residual
                bestIndex = index
            }
            index++
        }
        if (bestIndex >= 0) {
            matches += referenceMs to target[bestIndex]
            minimumTargetIndex = bestIndex + 1
        }
    }
    return matches
}

internal fun LongArray.sampledLowerBound(value: Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (this[middle] < value) low = middle + 1 else high = middle
    }
    return low
}

fun sampledCandidatesForParity(reference: String, target: String, seeds: String): List<String> {
    fun parse(text: String) = text.split(',').mapNotNull { it.toLongOrNull() }.toLongArray()
    val result = selectSampledCandidateKotlin(parse(reference).apply { sort() }, parse(target).apply { sort() },
        parse(seeds).take(SAMPLED_MAX_CANDIDATES).toLongArray()) ?: return emptyList()
    return listOf(result.offsetMs.toString(), result.matches.toString(), result.score.toBits().toString(),
        result.segments.toString(), result.margin.toBits().toString())
}
