package com.nuvio.app.features.autosync

internal inline fun forEachCoarseActivityScore(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    offsets: IntRange,
    noinline cancellationCheck: (() -> Unit)?,
    onScore: (offset: Int, score: Double) -> Unit,
) = forEachCoarseActivityScoreKotlin(reference, target, offsets, cancellationCheck,
    readBatch = { first, count -> coarseActivityScoresForPlatform(reference, target, first, count) },
    onScore = onScore,
)

internal expect fun coarseActivityScoresForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
): DoubleArray?

internal expect fun coarseActivitySweepForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): DoubleArray?

internal fun collectCoarseActivitySweep(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    offsets: IntRange,
    cancellationCheck: (() -> Unit)?,
): DoubleArray {
    val count = offsets.last - offsets.first + 1
    val native = coarseActivitySweepForPlatform(reference, target, offsets.first, count, cancellationCheck)
    if (native != null && native.size == count) return native

    val scores = DoubleArray(count) { Double.NaN }
    forEachCoarseActivityScore(reference, target, offsets, cancellationCheck) { offset, score ->
        scores[offset - offsets.first] = score
    }
    return scores
}
