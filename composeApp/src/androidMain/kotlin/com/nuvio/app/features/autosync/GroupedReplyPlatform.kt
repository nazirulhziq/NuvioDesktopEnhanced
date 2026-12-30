package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun refineGroupedReplyForPlatform(
    reference: List<SubtitleSyncCue>,
    target: List<SubtitleSyncCue>,
    result: AutoSyncTimelineRetimeResult,
    estimated: Set<Long>,
    cancellationCheck: (() -> Unit)?,
): AutoSyncTimelineRetimeResult? = null
