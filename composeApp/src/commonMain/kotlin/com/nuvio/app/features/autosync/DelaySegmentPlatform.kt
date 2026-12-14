package com.nuvio.app.features.autosync

internal expect fun validateDelaySegmentsForPlatform(
    reference: DelayActivity,
    target: DelayActivity,
    offset: Int,
    precisionOnly: Boolean,
    cancellationCheck: (() -> Unit)?,
): DelaySegmentAgreement?
