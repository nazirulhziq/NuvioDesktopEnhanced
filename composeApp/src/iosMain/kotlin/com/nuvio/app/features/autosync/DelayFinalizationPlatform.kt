package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun delayConfidenceFlagsForPlatform(input: LongArray): Int? = null
internal actual fun applyUniformDelayForPlatform(cues: List<SubtitleSyncCue>, offsetMs: Long): List<AutoSyncRetimedCue>? = null
