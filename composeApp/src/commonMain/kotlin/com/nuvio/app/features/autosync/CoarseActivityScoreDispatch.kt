package com.nuvio.app.features.autosync

private const val OFFSET_BATCH = 512
private const val CANCELLATION_INTERVAL = 64

/** Process results in Kotlin's original ascending offset order. */
internal inline fun forEachCoarseActivityScore(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    offsets: IntRange,
    noinline cancellationCheck: (() -> Unit)?,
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
            batch = coarseActivityScoresForPlatform(reference, target, offset, count)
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

internal expect fun coarseActivityScoresForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
): DoubleArray?
