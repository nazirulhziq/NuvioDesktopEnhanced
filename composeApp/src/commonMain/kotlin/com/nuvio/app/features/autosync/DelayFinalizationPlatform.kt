package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal expect fun delayConfidenceFlagsForPlatform(input: LongArray): Int?
internal expect fun applyUniformDelayForPlatform(cues: List<SubtitleSyncCue>, offsetMs: Long): List<AutoSyncRetimedCue>?
