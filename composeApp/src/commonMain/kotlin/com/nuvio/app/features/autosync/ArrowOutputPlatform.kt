package com.nuvio.app.features.autosync

internal expect fun rewriteArrowOutputForPlatform(text: String, edits: LongArray): String?
