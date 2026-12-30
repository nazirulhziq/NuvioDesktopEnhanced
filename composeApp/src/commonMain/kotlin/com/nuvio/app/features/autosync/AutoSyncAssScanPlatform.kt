package com.nuvio.app.features.autosync

internal expect fun scanAutoSyncAssForPlatform(text: String, cancellationCheck: (() -> Unit)?): AutoSyncAssRows?
