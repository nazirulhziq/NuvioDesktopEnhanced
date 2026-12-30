package com.nuvio.app.features.autosync

internal expect fun assembleMatroskaTimelineForPlatform(
    rows: LongArray,
    tracks: List<MatroskaCueTrack>,
    timestampScaleNs: Long,
): Map<Int, IndexedSubtitleTimeline>?
