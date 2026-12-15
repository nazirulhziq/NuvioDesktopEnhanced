package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun coarseActivityScoresForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
): DoubleArray? {
    if (System.getProperty("nuvio.autosync.coarse.rust") != "on") return null
    return DesktopCoarseActivityScores.score(reference, target, first, count)
}

internal actual fun coarseActivitySweepForPlatform(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    first: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): DoubleArray? {
    if (System.getProperty("nuvio.autosync.coarse.rust") != "on" ||
        System.getProperty("nuvio.autosync.sweep.rust") != "on"
    ) return null
    return DesktopCoarseActivityScores.sweep(reference, target, first, count, cancellationCheck)
}

internal object DesktopCoarseActivityScores {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_coarse")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    // Resolve the optional entry point before a real call so an exception
    // from the caller's cancellation callback always propagates.
    private val sweepAvailable by lazy {
        if (!available) {
            false
        } else {
            try {
                sweepNative(longArrayOf(), 0, longArrayOf(), 0, 0, 0, null)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun sweep(
        reference: ActivityScoreTimeline,
        target: ActivityScoreTimeline,
        first: Int,
        count: Int,
        cancellationCheck: (() -> Unit)?,
    ): DoubleArray? {
        if (count <= 0 || !sweepAvailable) return null
        return sweepNative(reference.packed, reference.binCount, target.packed, target.binCount,
            first, count, cancellationCheck)
    }

    @JvmStatic
    private external fun sweepNative(
        reference: LongArray,
        referenceBins: Int,
        target: LongArray,
        targetBins: Int,
        first: Int,
        count: Int,
        cancellationCheck: (() -> Unit)?,
    ): DoubleArray?

    fun score(reference: ActivityScoreTimeline, target: ActivityScoreTimeline, first: Int, count: Int): DoubleArray? {
        if (!available) return null
        return try {
            scoreNative(reference.packed, reference.binCount, target.packed, target.binCount, first, count)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    @JvmStatic
    private external fun scoreNative(
        reference: LongArray,
        referenceBins: Int,
        target: LongArray,
        targetBins: Int,
        first: Int,
        count: Int,
    ): DoubleArray?
}

internal fun verifyCoarseActivityPilot() {
    val reference = activityFromFixture("10".repeat(34) + "0001101".repeat(79))
    val target = activityFromFixture("1101".repeat(46))
    val first = -70
    val count = 1_027
    val start = System.nanoTime()
    val scores = coarseActivityScoresForPlatform(reference, target, first, 512)
    val backend = when {
        scores != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }
    val actual = ArrayList<Pair<Int, Long>>()
    forEachCoarseActivityScore(reference, target, first until first + count, null) { offset, score ->
        actual += offset to score.toBits()
    }
    val expected = (first until first + count).mapNotNull { offset ->
        scoreActivityOffsetKotlin(reference, target, offset)?.let { offset to it.toBits() }
    }
    check(actual.isNotEmpty() && actual == expected)
    WindowsPilot.record("CoarseAlignment", backend, start)
}

internal fun verifyCoarseSweepPilot() {
    val reference = activityFromFixture("0001101".repeat(617))
    val target = activityFromFixture("1101".repeat(746))
    val offsets = -336..691
    val started = System.nanoTime()
    var checks = 0
    val native = coarseActivitySweepForPlatform(reference, target, offsets.first, offsets.count()) { checks++ }
    val kotlin = DoubleArray(offsets.count()) { scoreActivityOffsetKotlin(reference, target, offsets.first + it) ?: Double.NaN }
    val actual = native ?: collectCoarseActivitySweep(reference, target, offsets, null)
    check(actual.contentEquals(kotlin) && actual.any { it.isFinite() })
    if (native != null) {
        check(checks == (offsets.count() + 63) / 64)
        var attempts = 0
        val canceled = java.util.concurrent.CancellationException("Coarse sweep self-check")
        val thrown = runCatching {
            coarseActivitySweepForPlatform(reference, target, offsets.first, offsets.count()) {
                if (++attempts == 4) throw canceled
            }
        }.exceptionOrNull()
        check(thrown === canceled && attempts == 4)
    }
    WindowsPilot.record("CoarseSweep", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, started)
}
