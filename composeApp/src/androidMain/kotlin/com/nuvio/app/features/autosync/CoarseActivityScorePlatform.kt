package com.nuvio.app.features.autosync

internal actual fun coarseActivityScoresForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
): DoubleArray? = null

internal actual fun coarseActivitySweepForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): DoubleArray? = null
