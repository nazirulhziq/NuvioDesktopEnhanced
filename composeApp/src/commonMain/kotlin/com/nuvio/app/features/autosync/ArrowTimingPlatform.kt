package com.nuvio.app.features.autosync

internal expect fun scanArrowTimingForPlatform(text: String): List<ArrowTimingSpan>?

internal expect fun scanAssTimingForPlatform(text: String): List<AssTimingSpan>?
