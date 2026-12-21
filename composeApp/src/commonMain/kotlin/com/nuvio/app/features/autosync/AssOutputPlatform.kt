package com.nuvio.app.features.autosync

internal expect fun rewriteAssOutputForPlatform(text: String, edits: LongArray): String?
