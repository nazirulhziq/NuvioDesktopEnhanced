package com.nuvio.app.features.autosync

internal expect fun findMatroskaMarkerOffsetsForPlatform(bytes: ByteArray, marker: ByteArray): IntArray?
