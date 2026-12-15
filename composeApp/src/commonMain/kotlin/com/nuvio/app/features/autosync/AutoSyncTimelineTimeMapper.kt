package com.nuvio.app.features.autosync

/** Maps a file's cue start/end times onto the accepted auto-sync timeline. */
internal class AutoSyncTimelineTimeMapper(private val timeline: AutoSyncTimelineRetimeResult) {
    fun map(queries: LongArray): LongArray =
        mapSubtitleBoundariesForPlatform(timeline, queries) ?: mapSubtitleBoundaryQueriesKotlin(
            count = timeline.cues.size,
            original = { index, kind ->
                val cue = timeline.cues[index]
                if (kind == 0) cue.originalStartTimeMs else cue.originalEndTimeMs
            },
            adjusted = { index, kind ->
                val cue = timeline.cues[index]
                if (kind == 0) cue.startTimeMs else cue.endTimeMs
            },
            queries = queries,
            scale = timeline.alignmentScale,
            intercept = timeline.alignmentInterceptMs,
        )
}
