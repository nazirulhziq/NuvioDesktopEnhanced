package com.nuvio.app.features.autosync

internal expect fun readMatroskaHeaderIndexForPlatform(bytes: ByteArray, seek: Boolean): LongArray?
