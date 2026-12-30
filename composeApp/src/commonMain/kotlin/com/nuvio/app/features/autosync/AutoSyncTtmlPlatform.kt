package com.nuvio.app.features.autosync

internal expect fun parseAutoSyncTtmlForPlatform(
    text: String,
    cancellationCheck: (() -> Unit)?,
): List<AutoSyncTtmlCue>?
