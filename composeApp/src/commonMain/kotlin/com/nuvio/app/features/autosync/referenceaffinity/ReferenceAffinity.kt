package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToLong

private const val REFERENCE_SAMPLES = 24
private const val TARGET_SAMPLES = 32
private const val EVIDENCE_FIELDS = 34

// [sample count, seen hit-count mask, least residual for each hit count 1..32].
internal fun referenceAffinityEvidenceKotlin(reference: LongArray, target: LongArray): LongArray {
    val result = LongArray(EVIDENCE_FIELDS)
    if (reference.size < 4 || target.size < 4) return result
    val referenceSample = affinitySample(reference, REFERENCE_SAMPLES)
    val targetSample = affinitySample(target, TARGET_SAMPLES)
    result[0] = targetSample.size.toLong()
    val scales = mutableListOf(1.0, 25.0 / 23.976, 23.976 / 25.0, 25.0 / 24.0, 24.0 / 25.0, 24.0 / 23.976, 23.976 / 24.0)
    val referenceSpan = reference.last() - reference.first()
    val targetSpan = target.last() - target.first()
    if (referenceSpan > 0L && targetSpan > 0L) {
        val observed = referenceSpan.toDouble() / targetSpan.toDouble()
        if (observed in 0.94..1.06 && scales.none { abs(it - observed) < 0.00035 }) scales += observed
    }
    for (scale in scales) {
        val projected = LongArray(targetSample.size) { (targetSample[it].toDouble() * scale).roundToLong() }
        val offsets = LinkedHashSet<Long>()
        for (anchor in 0..3) {
            offsets += referenceSample[anchor * referenceSample.lastIndex / 3] - projected[anchor * projected.lastIndex / 3]
        }
        for (offset in offsets) {
            var hits = 0
            var total = 0L
            for (start in projected) {
                val distance = nearestAffinityDistance(reference, start + offset)
                if (distance <= 1_800L) {
                    hits++
                    total += distance
                }
            }
            if (hits == 0) continue
            val bit = 1L shl hits
            if (result[1] and bit == 0L || total < result[hits + 1]) result[hits + 1] = total
            result[1] = result[1] or bit
        }
    }
    return result
}

internal fun scoreReferenceAffinity(evidence: LongArray): Double {
    var best = 0.0
    val sampleCount = evidence[0].toInt()
    for (hits in 1..sampleCount) {
        if (evidence[1] and (1L shl hits) == 0L) continue
        val participation = hits.toDouble() / sampleCount
        val meanResidual = evidence[hits + 1].toDouble() / hits
        val score = participation * 0.80 + exp(-meanResidual / 900.0) * 0.20
        if (score > best) best = score
    }
    return best.coerceIn(0.0, 1.0)
}

private fun affinitySample(cues: LongArray, maxSamples: Int): LongArray {
    if (cues.size <= maxSamples) return cues
    return (0 until maxSamples).map { cues[(it.toLong() * cues.lastIndex / (maxSamples - 1)).toInt()] }
        .distinct().toLongArray()
}

private fun nearestAffinityDistance(reference: LongArray, start: Long): Long {
    var low = 0
    var high = reference.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (reference[middle] < start) low = middle + 1 else high = middle
    }
    var distance = if (low < reference.size) abs(reference[low] - start) else Long.MAX_VALUE
    if (low > 0) distance = minOf(distance, abs(reference[low - 1] - start))
    return distance
}

fun referenceAffinityForParity(reference: String, target: String): List<Long> {
    fun parse(value: String) = value.split(',').mapNotNull { part ->
        part.takeIf { digits -> digits.all { it in '0'..'9' || it == '+' || it == '-' } }?.toLongOrNull()
    }.toLongArray()
    return referenceAffinityEvidenceKotlin(parse(reference), parse(target)).toList()
}
