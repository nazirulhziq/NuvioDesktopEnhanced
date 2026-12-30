package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal expect fun orderReferenceRowsForPlatform(size: Int, rowAt: (Int) -> ReferenceRankRow): IntArray?
internal expect fun deduplicateReferenceCuesForPlatform(
    cues: List<SubtitleSyncCue>,
    normalizedText: (String) -> String,
): List<SubtitleSyncCue>?
