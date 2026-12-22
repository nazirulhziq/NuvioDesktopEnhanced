package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun referenceAffinityEvidenceForPlatform(reference: LongArray, target: LongArray): LongArray? {
    if (reference.size !in 48..512 || target.size !in 48..512 ||
        System.getProperty("nuvio.autosync.referenceaffinity.rust") != "on"
    ) return null
    return DesktopReferenceAffinity.measure(reference, target)
}

internal object DesktopReferenceAffinity {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_reference_affinity")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun measure(reference: LongArray, target: LongArray): LongArray? {
        if (!available) return null
        return try {
            measureNative(reference, target)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun measureNative(reference: LongArray, target: LongArray): LongArray?
}

internal fun verifyReferenceAffinityPilot() {
    val reference = LongArray(120) { 1_000L + it * 2_889L }
    val target = LongArray(120) { reference[it] + 2_000L }
    val before = System.nanoTime()
    val expected = referenceAffinityEvidenceKotlin(reference, target)
    check(scoreReferenceAffinity(expected) == 1.0)
    val actual = referenceAffinityEvidenceForPlatform(reference, target)
    if (actual != null) check(actual.contentEquals(expected))
    WindowsPilot.record("ReferenceAffinity", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
