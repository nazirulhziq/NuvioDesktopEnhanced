package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun sampledVotesForPlatform(reference: LongArray, target: LongArray): LongArray? {
    if (System.getProperty("nuvio.autosync.sampledvotes.rust") != "on") return null
    return DesktopSampledVotes.count(reference, target)
}

internal object DesktopSampledVotes {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_sampled_votes")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun count(reference: LongArray, target: LongArray): LongArray? {
        if (!available) return null
        return try {
            countNative(reference, target)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun countNative(reference: LongArray, target: LongArray): LongArray?
}

internal fun verifySampledVotesPilot() {
    val reference = longArrayOf(0, 0)
    val target = longArrayOf(-125, 125, 180_000, 180_001)
    val before = System.nanoTime()
    val counts = linkedMapOf<Long, Int>()
    visitSampledVotesKotlin(reference, target) { counts[it] = (counts[it] ?: 0) + 1 }
    check(counts.entries.map { it.key to it.value } == listOf(1L to 2, 0L to 2, -720L to 2))
    val native = sampledVotesForPlatform(reference, target)
    if (native != null) check(native.contentEquals(longArrayOf(1, 2, 0, 2, -720, 2)))
    WindowsPilot.record("SampledVotes", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
