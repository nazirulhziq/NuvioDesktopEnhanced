package com.nuvio.app.features.autosync

internal expect fun matchCueGroupsForPlatform(
    input: CueMatchInput,
    cancellationCheck: (() -> Unit)?,
): CueMatchResult?
