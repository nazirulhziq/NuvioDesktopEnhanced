package com.nuvio.app.features.autosync

internal fun selectCoarseTransform(sweeps: List<CoarseScoreSweep>, targetEndMs: Double): CoarseSelection? =
    selectCoarseTransformForPlatform(sweeps, targetEndMs) ?: selectCoarseTransformKotlin(sweeps, targetEndMs)

internal expect fun selectCoarseTransformForPlatform(
    sweeps: List<CoarseScoreSweep>,
    targetEndMs: Double,
): CoarseSelection?
