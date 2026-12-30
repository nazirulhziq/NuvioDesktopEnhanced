package com.nuvio.app.features.autosync

internal actual fun assembleMatroskaTimelineForPlatform(
    rows: LongArray,
    tracks: List<MatroskaCueTrack>,
    timestampScaleNs: Long,
): Map<Int, IndexedSubtitleTimeline>? = null
