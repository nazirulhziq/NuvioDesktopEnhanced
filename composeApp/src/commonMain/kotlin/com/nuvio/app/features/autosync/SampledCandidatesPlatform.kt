package com.nuvio.app.features.autosync

internal expect fun selectSampledCandidateForPlatform(
    reference: LongArray, target: LongArray, seeds: LongArray,
): SampledCandidateSelection?
