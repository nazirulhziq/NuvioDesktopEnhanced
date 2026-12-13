package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun selectCoarseTransformForPlatform(
    sweeps: List<CoarseScoreSweep>,
    targetEndMs: Double,
): CoarseSelection? {
    if (System.getProperty("nuvio.autosync.ranking.rust") != "on") return null
    return DesktopCoarseRanking.select(sweeps, targetEndMs)
}

internal object DesktopCoarseRanking {
    // Small sweeps benefit from native ranking. Copying wider score arrays costs more than Kotlin scanning them.
    private const val MAX_NATIVE_SCORES = 8_192

    private val available by lazy {
        try {
            WindowsPilot.load("autosync_ranking")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun select(sweeps: List<CoarseScoreSweep>, targetEndMs: Double): CoarseSelection? {
        if (sweeps.isEmpty() || sweeps.sumOf { it.scores.size } > MAX_NATIVE_SCORES || !available) return null
        return try {
            selectNative(
                DoubleArray(sweeps.size) { sweeps[it].scale },
                IntArray(sweeps.size) { sweeps[it].firstBin },
                Array(sweeps.size) { sweeps[it].scores },
                targetEndMs,
            )
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun selectNative(
        scales: DoubleArray,
        starts: IntArray,
        scores: Array<DoubleArray>,
        targetEndMs: Double,
    ): CoarseSelection?
}

internal fun verifyCoarseRankingPilot() {
    val sweeps = listOf(
        CoarseScoreSweep(1.0, -2, doubleArrayOf(0.8, 0.799, Double.NaN, 0.79)),
        CoarseScoreSweep(0.96, -2, doubleArrayOf(0.8, Double.NaN, 0.75)),
    )
    val before = System.nanoTime()
    val actual = selectCoarseTransformForPlatform(sweeps, 2_000_000.0)
    val expected = checkNotNull(selectCoarseTransformKotlin(sweeps, 2_000_000.0))
    check(expected.scale == 1.0 && expected.offset == -1_000L && expected.plateauEnd == -500L)
    if (actual != null) check(actual == expected)
    val backend = when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }
    WindowsPilot.record("CoarseRanking", backend, before)
}
