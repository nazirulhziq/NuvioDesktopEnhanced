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
