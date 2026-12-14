package com.nuvio.app.features.autosync

internal expect fun summarizeCueMatchesWithCoverageForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    groups: List<AutoSyncCueGroup>,
): CueMatchSummaryResult?

internal data class CueMatchSummaryResult(val summary: CueMatchSummary, val structuralCoverage: Int?)
