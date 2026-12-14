package com.nuvio.app.features.autosync

import kotlin.math.abs

internal class DelayActivity(
    val packed: LongArray,
    val prefix: IntArray,
    val firstActive: Int,
    val lastActive: Int,
)

internal data class DelaySegmentAgreement(val available: Int, val passed: Int)

internal inline fun validateDelaySegmentsKotlin(
    reference: DelayActivity,
    target: DelayActivity,
    offset: Int,
    precisionOnly: Boolean,
    noinline cancellationCheck: (() -> Unit)?,
    intersection: (LongArray, LongArray, Int, Int, Int) -> Int,
): DelaySegmentAgreement {
    var available = 0
    var passed = 0
    val span = target.lastActive - target.firstActive + 1
    for (segment in 0..2) {
        cancellationCheck?.invoke()
        if (span <= 0) continue
        val first = target.firstActive + span * segment / 3
        val last = if (segment == 2) target.lastActive else target.firstActive + span * (segment + 1) / 3 - 1
        if (last < first) continue
        val visible = target.prefix[last + 1] - target.prefix[first]
        if (visible <= 0) continue
        if (precisionOnly) {
            available++
            val coverage = intersection(reference.packed, target.packed, offset, first, last).toDouble() / visible
            if (coverage >= 0.68) passed++
            continue
        }
        var strongest = Double.NEGATIVE_INFINITY
        var near = Double.NEGATIVE_INFINITY
        for (delta in -10..10) {
            val candidate = offset + delta
            val refFrom = maxOf(0, first + candidate)
            val refTo = minOf(reference.prefix.size - 2, last + candidate)
            if (refTo < refFrom) continue
            val refActive = reference.prefix[refTo + 1] - reference.prefix[refFrom]
            if (refActive <= 0) continue
            val overlap = intersection(reference.packed, target.packed, candidate, first, last).toDouble()
            val score = (overlap / visible) * 0.72 + (overlap / refActive) * 0.28
            strongest = maxOf(strongest, score)
            if (abs(delta) <= 5) near = maxOf(near, score)
        }
        if (strongest == Double.NEGATIVE_INFINITY) continue
        available++
        if (strongest >= 0.68 && near >= strongest - 0.005) passed++
    }
    return DelaySegmentAgreement(available, passed)
}

fun delaySegmentsForParity(reference: String, target: String, offset: Int, precisionOnly: Boolean): List<Int> {
    if (reference.length > 288_001 || target.length > 288_001 || offset !in -1_000_000..1_000_000) return emptyList()
    fun fixture(bits: String): DelayActivity {
        val words = LongArray((bits.length + 63) / 64)
        val prefix = IntArray(bits.length + 1)
        for (index in bits.indices) {
            val on = bits[index] == '1'
            if (on) words[index / 64] = words[index / 64] or (1L shl (index % 64))
            prefix[index + 1] = prefix[index] + if (on) 1 else 0
        }
        return DelayActivity(words, prefix, bits.indexOf('1').coerceAtLeast(0), bits.lastIndexOf('1'))
    }
    fun set(words: LongArray, index: Int): Boolean =
        index >= 0 && index / 64 < words.size && (words[index / 64] ushr (index % 64) and 1L) != 0L

    val result = validateDelaySegmentsKotlin(fixture(reference), fixture(target), offset, precisionOnly, null) { r, t, delta, start, end ->
        (start..end).count { set(t, it) && set(r, it + delta) }
    }
    return listOf(result.available, result.passed)
}
