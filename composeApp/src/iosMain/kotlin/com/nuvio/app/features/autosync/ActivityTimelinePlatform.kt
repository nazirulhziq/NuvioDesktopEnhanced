package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun buildActivityTimelineForPlatform(
    cues: List<SubtitleSyncCue>,
    scale: Double,
    binMs: Long,
): ActivityTimeline? = null

internal actual fun prepareUnitActivityForPlatform(
    cues: List<SubtitleSyncCue>,
): AutoSyncTimelineRetimer.PreparedActivity? = null
