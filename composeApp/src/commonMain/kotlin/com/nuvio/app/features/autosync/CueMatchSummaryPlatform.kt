package com.nuvio.app.features.autosync

internal expect fun summarizeCueMatchesForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    groups: List<AutoSyncCueGroup>,
): CueMatchSummary?
