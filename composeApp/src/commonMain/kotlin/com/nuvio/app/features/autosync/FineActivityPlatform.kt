package com.nuvio.app.features.autosync

internal expect fun selectFineOffsetForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    referenceStarts: LongArray,
    targetStarts: LongArray,
    scale: Double,
    firstBin: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): FineOffset?
