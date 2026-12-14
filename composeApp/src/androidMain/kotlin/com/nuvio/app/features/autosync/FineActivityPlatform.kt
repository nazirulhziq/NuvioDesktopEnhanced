package com.nuvio.app.features.autosync

internal actual fun selectFineOffsetForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    referenceStarts: LongArray,
    targetStarts: LongArray,
    scale: Double,
    firstBin: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): FineOffset? = null
