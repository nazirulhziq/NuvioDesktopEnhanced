package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun selectSampledCandidateForPlatform(
    reference: LongArray, target: LongArray, seeds: LongArray,
): SampledCandidateSelection? {
    if (System.getProperty("nuvio.autosync.sampledcandidates.rust") != "on") return null
    return DesktopSampledCandidates.select(reference, target, seeds)
}

internal object DesktopSampledCandidates {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_sampled_candidates")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun select(reference: LongArray, target: LongArray, seeds: LongArray): SampledCandidateSelection? {
        if (!available || seeds.isEmpty()) return null
        val result = try {
            selectNative(reference, target, seeds)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (result.size != 5) return null
        return SampledCandidateSelection(
            offsetMs = result[0],
            matches = result[1].toInt(),
            score = Double.fromBits(result[2]),
            segments = result[3].toInt(),
            margin = Double.fromBits(result[4]),
        )
    }

    @JvmStatic
    private external fun selectNative(reference: LongArray, target: LongArray, seeds: LongArray): LongArray?
}

internal fun verifySampledCandidatesPilot() {
    val reference = longArrayOf(1_500, 5_500, 9_500, 13_500)
    val target = longArrayOf(0, 4_000, 8_000, 12_000)
    val seeds = longArrayOf(1_400, 8_500)
    val before = System.nanoTime()
    val result = selectSampledCandidateForPlatform(reference, target, seeds)
    val expected = checkNotNull(selectSampledCandidateKotlin(reference, target, seeds))
    check(expected.offsetMs == 1_500L && expected.matches == 4 && expected.segments == 3)
    if (result != null) check(result == expected)
    WindowsPilot.record("SampledCandidates", when {
        result != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
