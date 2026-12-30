package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun orderReferenceRowsForPlatform(size: Int, rowAt: (Int) -> ReferenceRankRow): IntArray? = null
internal actual fun deduplicateReferenceCuesForPlatform(
    cues: List<SubtitleSyncCue>,
    normalizedText: (String) -> String,
): List<SubtitleSyncCue>? = null
