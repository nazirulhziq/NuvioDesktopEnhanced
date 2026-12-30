package com.nuvio.app.features.autosync

internal expect fun decodeMatroskaCueRowsForPlatform(bytes: ByteArray, tracks: IntArray): LongArray?
