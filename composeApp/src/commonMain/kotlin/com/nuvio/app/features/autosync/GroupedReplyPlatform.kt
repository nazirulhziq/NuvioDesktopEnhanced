package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal expect fun refineGroupedReplyForPlatform(
    reference: List<SubtitleSyncCue>,
    target: List<SubtitleSyncCue>,
    result: AutoSyncTimelineRetimeResult,
    estimated: Set<Long>,
    cancellationCheck: (() -> Unit)?,
): AutoSyncTimelineRetimeResult?
