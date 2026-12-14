package com.nuvio.app.features.autosync

internal expect fun buildCueMatchCentersForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    targetEnd: Double,
): IntArray?
