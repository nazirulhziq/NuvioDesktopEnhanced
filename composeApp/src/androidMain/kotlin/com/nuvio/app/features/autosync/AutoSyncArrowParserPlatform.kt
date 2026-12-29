package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun parseArrowSubtitleForPlatform(
    text: String,
    webVtt: Boolean,
    cancellationCheck: (() -> Unit)?,
): List<SubtitleSyncCue>? = null
