package com.nuvio.app.features.autosync

internal expect fun normalizeCueTextBatchForPlatform(texts: List<String>): List<String>?
