package com.nuvio.app.features.autosync

import kotlin.math.max
import kotlin.math.min

internal class ActivityScoreTimeline(
    val packed: LongArray,
    val prefix: IntArray,
    val firstActive: Int,
    val lastActive: Int,
) {
    val binCount: Int get() = prefix.size - 1
}

internal fun countShiftedActivityIntersection(
    reference: LongArray,
    target: LongArray,
    offsetBins: Int,
    sourceStart: Int,
    sourceEnd: Int,
): Int {
    if (sourceEnd < sourceStart) return 0

    val firstWord = sourceStart ushr 6
    val lastWord = sourceEnd ushr 6
    var intersection = 0

    for (wordIndex in firstWord..lastWord) {
        val alignedReference = packedActivityWindow(
            packed = reference,
            startBit = (wordIndex shl 6) + offsetBins,
        )
        val firstBit = if (wordIndex == firstWord) sourceStart and 63 else 0
        val lastBit = if (wordIndex == lastWord) sourceEnd and 63 else 63
        val mask = activityRangeMask(firstBit, lastBit)
        intersection +=
            (target[wordIndex] and alignedReference and mask).countOneBits()
    }

    return intersection
}

private fun packedActivityWindow(
    packed: LongArray,
    startBit: Int,
): Long {
    val wordIndex = startBit shr 6
    val bitOffset = startBit and 63
    val low = if (wordIndex in packed.indices) packed[wordIndex] else 0L
    if (bitOffset == 0) return low

    val highIndex = wordIndex + 1
    val high = if (highIndex in packed.indices) packed[highIndex] else 0L
    return (low ushr bitOffset) or (high shl (64 - bitOffset))
}

private fun activityRangeMask(
    firstBit: Int,
    lastBit: Int,
): Long {
    val lower = -1L shl firstBit
    val upper = if (lastBit == 63) -1L else (1L shl (lastBit + 1)) - 1L
    return lower and upper
}

internal fun scoreActivityOffsetKotlin(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    offsetBins: Int,
): Double? {
    val sourceStart = max(0, -offsetBins)
    val sourceEnd = min(target.binCount - 1, reference.binCount - 1 - offsetBins)
    if (sourceEnd < sourceStart) return null
    val visibleTarget = target.prefix[sourceEnd + 1] - target.prefix[sourceStart]
    if (visibleTarget <= 0) return null

    val intersection = countShiftedActivityIntersection(
        reference = reference.packed,
        target = target.packed,
        offsetBins = offsetBins,
        sourceStart = sourceStart,
        sourceEnd = sourceEnd,
    )

    val referenceWindowStart = max(0, target.firstActive + offsetBins)
    val referenceWindowEnd = min(reference.binCount - 1, target.lastActive + offsetBins)
    if (referenceWindowEnd < referenceWindowStart) return null
    val referenceInWindow =
        reference.prefix[referenceWindowEnd + 1] - reference.prefix[referenceWindowStart]
    if (referenceInWindow <= 0) return null

    val precision = intersection.toDouble() / visibleTarget.toDouble()
    val recall = intersection.toDouble() / referenceInWindow.toDouble()
    val visibility = visibleTarget.toDouble() / target.prefix.last().toDouble()
    return (precision * 0.72 + recall * 0.28) *
        (0.85 + 0.15 * visibility.coerceIn(0.0, 1.0))
}

internal fun activityFromFixture(bits: String): ActivityScoreTimeline {
    val packed = LongArray((bits.length + 63) ushr 6)
    val prefix = IntArray(bits.length + 1)
    for ((index, bit) in bits.withIndex()) {
        val active = bit == '1'
        if (active) packed[index ushr 6] = packed[index ushr 6] or (1L shl (index and 63))
        prefix[index + 1] = prefix[index] + if (active) 1 else 0
    }
    return ActivityScoreTimeline(packed, prefix, bits.indexOf('1'), bits.lastIndexOf('1'))
}

fun coarseScoresForParity(referenceBits: String, targetBits: String, first: Int, count: Int): List<String> {
    if (count !in 1..131_072 || first !in -1_000_000..1_000_000 ||
        referenceBits.length > 58_000 || targetBits.length > 58_000) return emptyList()
    val reference = activityFromFixture(referenceBits)
    val target = activityFromFixture(targetBits)
    val scores = MutableList(count) { "-" }
    forEachCoarseActivityScoreKotlin(reference, target, first until (first + count), null, { _, _ -> null }) { offset, score ->
        scores[offset - first] = score.toBits().toString()
    }
    return scores
}

private const val OFFSET_BATCH = 512
private const val CANCELLATION_INTERVAL = 64

/** Process results in Kotlin's original ascending offset order. */
internal inline fun forEachCoarseActivityScoreKotlin(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    offsets: IntRange,
    noinline cancellationCheck: (() -> Unit)?,
    readBatch: (first: Int, count: Int) -> DoubleArray?,
    onScore: (offset: Int, score: Double) -> Unit,
) {
    var batch: DoubleArray? = null
    var batchStart = offsets.first
    var tryNative = true
    for (offset in offsets) {
        val index = offset - offsets.first
        if (index % CANCELLATION_INTERVAL == 0) cancellationCheck?.invoke()
        if (tryNative && index % OFFSET_BATCH == 0) {
            batchStart = offset
            val count = minOf(OFFSET_BATCH, offsets.last - offset + 1)
            batch = readBatch(offset, count)
                ?.takeIf { it.size == count }
            // Use Kotlin for the rest of this sweep if the native call was unavailable.
            tryNative = batch != null
        }
        val values = batch
        val score = if (values == null) scoreActivityOffsetKotlin(reference, target, offset) ?: continue
            else values[offset - batchStart]
        if (!score.isNaN()) onScore(offset, score)
    }
}
