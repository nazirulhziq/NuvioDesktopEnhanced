package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import java.util.concurrent.CancellationException

internal actual fun validateDelaySegmentsForPlatform(
    reference: DelayActivity,
    target: DelayActivity,
    offset: Int,
    precisionOnly: Boolean,
    cancellationCheck: (() -> Unit)?,
): DelaySegmentAgreement? {
    // Copying the packed arrays pays off only for a wide segment search.
    if (precisionOnly || target.lastActive - target.firstActive + 1 < 32_000 ||
        System.getProperty("nuvio.autosync.delayvalidation.rust") != "on"
    ) return null
    return DesktopDelaySegmentValidation.validate(reference, target, offset, precisionOnly, cancellationCheck)
}

internal object DesktopDelaySegmentValidation {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_delay_validation")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun validate(
        reference: DelayActivity,
        target: DelayActivity,
        offset: Int,
        precisionOnly: Boolean,
        cancellationCheck: (() -> Unit)?,
    ): DelaySegmentAgreement? {
        if (!available) return null
        val encoded = try {
            validateNative(reference.packed, reference.prefix.size - 1, target.packed, target.prefix.size - 1,
                offset, precisionOnly, cancellationCheck)
        } catch (_: LinkageError) {
            return null
        }
        if (encoded < 0) return null
        return DelaySegmentAgreement(encoded / 4, encoded % 4)
    }

    @JvmStatic
    private external fun validateNative(
        reference: LongArray, referenceBins: Int,
        target: LongArray, targetBins: Int,
        offset: Int, precisionOnly: Boolean, cancellationCheck: (() -> Unit)?,
    ): Int
}

internal fun verifyDelaySegmentValidationPilot() {
    val bits = activityFromFixture("11010100011".repeat(4_000))
    val activity = DelayActivity(bits.packed, bits.prefix, bits.firstActive, bits.lastActive)
    val before = System.nanoTime()
    var checks = 0
    val native = validateDelaySegmentsForPlatform(activity, activity, 0, false) { checks++ }
    val kotlin = validateDelaySegmentsKotlin(activity, activity, 0, false, null, ::countShiftedActivityIntersection)
    check(kotlin == DelaySegmentAgreement(3, 3))
    if (native != null) {
        check(native == kotlin && checks == 3)
        val cancelled = CancellationException("Delay-segment validation self-check")
        val thrown = runCatching {
            validateDelaySegmentsForPlatform(activity, activity, 0, false) { throw cancelled }
        }.exceptionOrNull()
        check(thrown === cancelled)
    }
    WindowsPilot.record("DelaySegmentValidation", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
