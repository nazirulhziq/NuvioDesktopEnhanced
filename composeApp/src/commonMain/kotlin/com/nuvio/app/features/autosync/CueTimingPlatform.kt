package com.nuvio.app.features.autosync

internal expect fun applyCueTimingForPlatform(
    original: LongArray,
    scale: Double,
    interceptMs: Double,
    anchors: LongArray,
): List<AutoSyncRetimedCue>?
