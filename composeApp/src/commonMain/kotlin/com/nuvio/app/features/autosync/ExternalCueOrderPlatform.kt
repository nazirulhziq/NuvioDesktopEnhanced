package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal expect fun normalizeExternalCuesForPlatform(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue>?
