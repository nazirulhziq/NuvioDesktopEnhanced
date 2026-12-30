package com.nuvio.app.features.autosync

internal expect fun readMp4SamplesForPlatform(bytes: ByteArray, bounds: IntArray): Mp4SampleWalk?
