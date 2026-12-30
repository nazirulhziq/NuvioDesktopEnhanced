package com.nuvio.app.features.autosync

internal actual fun applyMp4SubtitleEditsForPlatform(
    samples: Mp4SampleWalk,
    timescale: Long,
    movieTimescale: Long,
    edits: Mp4EditList?,
): Mp4EditedSamples? = null
