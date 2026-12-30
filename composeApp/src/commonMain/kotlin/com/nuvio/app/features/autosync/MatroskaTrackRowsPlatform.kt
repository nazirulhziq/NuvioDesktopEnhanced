package com.nuvio.app.features.autosync

internal expect fun readMatroskaTrackRowsForPlatform(bytes: ByteArray): IntArray?
