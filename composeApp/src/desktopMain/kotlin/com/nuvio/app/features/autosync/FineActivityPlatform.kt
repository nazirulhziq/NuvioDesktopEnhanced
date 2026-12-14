package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun selectFineOffsetForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    referenceStarts: LongArray,
    targetStarts: LongArray,
    scale: Double,
    firstBin: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): FineOffset? {
    if (System.getProperty("nuvio.autosync.fine.rust") != "on") return null
    return DesktopFineActivitySearch.select(reference, target, referenceStarts, targetStarts,
        scale, firstBin, count, cancellationCheck)
}

internal object DesktopFineActivitySearch {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_fine")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun select(
        reference: ActivityScoreTimeline,
        target: ActivityScoreTimeline,
        referenceStarts: LongArray,
        targetStarts: LongArray,
        scale: Double,
        firstBin: Int,
        count: Int,
        cancellationCheck: (() -> Unit)?,
    ): FineOffset? {
        if (!available) return null
        return try {
            selectNative(reference.packed, reference.binCount, target.packed, target.binCount,
                referenceStarts, targetStarts, scale, firstBin, count, cancellationCheck)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun selectNative(
        reference: LongArray,
        referenceBins: Int,
        target: LongArray,
        targetBins: Int,
        referenceStarts: LongArray,
        targetStarts: LongArray,
        scale: Double,
        firstBin: Int,
        count: Int,
        cancellationCheck: (() -> Unit)?,
    ): FineOffset?
}

internal fun verifyFineActivityPilot() {
    val reference = activityFromFixture("1".repeat(64))
    val target = activityFromFixture("111")
    val referenceStarts = longArrayOf(700)
    val targetStarts = longArrayOf(0)
    val before = System.nanoTime()
    val actual = selectFineOffsetForPlatform(reference, target, referenceStarts, targetStarts, 1.0, 0, 23, null)
    val expected = selectFineOffsetKotlin(reference, target, referenceStarts, targetStarts, 1.0, 0, 23, null)
    check(expected == FineOffset(7, 1.0))
    if (actual != null) {
        check(actual == expected)
        val cancelled = java.util.concurrent.CancellationException("Fine refinement self-check")
        val thrown = runCatching {
            selectFineOffsetForPlatform(reference, target, referenceStarts, targetStarts, 1.0, 0, 23) { throw cancelled }
        }.exceptionOrNull()
        check(thrown === cancelled)
    }
    WindowsPilot.record("FineRefinement", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
