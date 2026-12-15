package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal expect fun buildActivityTimelineForPlatform(
    cues: List<SubtitleSyncCue>,
    scale: Double,
    binMs: Long,
): ActivityTimeline?

internal expect fun prepareUnitActivityForPlatform(
    cues: List<SubtitleSyncCue>,
): AutoSyncTimelineRetimer.PreparedActivity?
