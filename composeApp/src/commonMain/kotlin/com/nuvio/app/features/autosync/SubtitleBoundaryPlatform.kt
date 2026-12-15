package com.nuvio.app.features.autosync

internal expect fun mapSubtitleBoundariesForPlatform(
    timeline: AutoSyncTimelineRetimeResult, queries: LongArray,
): LongArray?
