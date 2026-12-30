package com.nuvio.app.features.autosync

internal expect fun scanSubtitleCharsetForPlatform(bytes: ByteArray, offset: Int, length: Int, mode: Int): IntArray?
