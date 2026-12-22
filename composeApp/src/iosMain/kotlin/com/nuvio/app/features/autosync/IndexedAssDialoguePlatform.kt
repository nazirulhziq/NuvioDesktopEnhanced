package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun filterIndexedAssDialogueForPlatform(
    cues: List<SubtitleSyncCue>,
    estimatedEndStartsMs: Set<Long>,
): List<SubtitleSyncCue>? = null
