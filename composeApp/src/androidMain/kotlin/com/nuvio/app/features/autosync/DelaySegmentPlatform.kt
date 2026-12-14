package com.nuvio.app.features.autosync

internal actual fun validateDelaySegmentsForPlatform(
    reference: DelayActivity,
    target: DelayActivity,
    offset: Int,
    precisionOnly: Boolean,
    cancellationCheck: (() -> Unit)?,
): DelaySegmentAgreement? = null
