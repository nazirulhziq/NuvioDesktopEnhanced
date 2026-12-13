package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun matchCueGroupsForPlatform(
    input: CueMatchInput,
    cancellationCheck: (() -> Unit)?,
): CueMatchResult? {
    if (System.getProperty("nuvio.autosync.match.rust") != "on") return null
    return DesktopCueMatcher.match(input, cancellationCheck)
}

internal object DesktopCueMatcher {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_cue_match")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun match(input: CueMatchInput, cancellationCheck: (() -> Unit)?): CueMatchResult? {
        if (!available) return null
        val wire = try {
            matchNative(
                input.referenceStarts, input.referenceEnds, input.estimatedEndPrefix,
                input.transformedTargetStarts, input.transformedTargetEnds, input.centers,
                cancellationCheck,
            )
        } catch (_: UnsatisfiedLinkError) {
            return null
        } ?: return null
        if (wire.isEmpty()) return CueMatchResult(null)
        if (wire.size % 6 != 0) return null
        var nextReference = 0L
        var nextTarget = 0L
        val steps = buildList {
            for (index in wire.indices step 6) {
                val code = wire[index]
                val reference = wire[index + 1]
                val target = wire[index + 2]
                val referenceCount = wire[index + 3]
                val targetCount = wire[index + 4]
                val cost = Double.fromBits(wire[index + 5])
                val step = when (code) {
                    1L -> if (referenceCount in 1..3 && targetCount in 1..3) Step.GROUP else return null
                    2L -> if (referenceCount == 1L && targetCount == 0L) Step.SKIP_REFERENCE else return null
                    3L -> if (referenceCount == 0L && targetCount == 1L) Step.SKIP_TARGET else return null
                    else -> return null
                }
                if (reference != nextReference || target != nextTarget || !cost.isFinite()) return null
                nextReference += referenceCount
                nextTarget += targetCount
                if (nextReference > input.referenceStarts.size || nextTarget > input.transformedTargetStarts.size) return null
                add(BacktrackStep(step, reference.toInt(), target.toInt(), referenceCount.toInt(), targetCount.toInt(), cost))
            }
        }
        if (nextTarget != input.transformedTargetStarts.size.toLong()) return null
        return CueMatchResult(steps)
    }

    @JvmStatic
    private external fun matchNative(
        referenceStarts: DoubleArray,
        referenceEnds: DoubleArray,
        estimatedEndPrefix: IntArray,
        targetStarts: DoubleArray,
        targetEnds: DoubleArray,
        centers: IntArray,
        cancellationCheck: (() -> Unit)?,
    ): LongArray?
}

internal fun verifyCueMatcherPilot() {
    val starts = DoubleArray(40) { it * 2_543.0 }
    val ends = DoubleArray(40) { starts[it] + 900.0 }
    val input = CueMatchInput(starts, ends, IntArray(41), starts, ends, IntArray(41) { it })
    val before = System.nanoTime()
    var checks = 0
    val native = matchCueGroupsForPlatform(input) { checks++ }
    val expected = matchCueGroupsKotlin(input, null)
    check(expected.steps?.size == 40)
    if (native != null) {
        check(native == expected && checks >= 2)
        val cancellation = kotlinx.coroutines.CancellationException("Cue matching self-check")
        val raised = runCatching { matchCueGroupsForPlatform(input) { throw cancellation } }.exceptionOrNull()
        check(raised === cancellation)
    }
    val tie = CueMatchInput(
        doubleArrayOf(0.0), doubleArrayOf(1_000.0), intArrayOf(0, 0),
        doubleArrayOf(23.0), doubleArrayOf(5_587.0), intArrayOf(1, 1),
    )
    check(matchCueGroupsKotlin(tie, null, requireUniqueEnd = true).tied)
    check(matchCueGroupsForPlatform(tie, null) == null)
    val backend = when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }
    WindowsPilot.record("CueMatching", backend, before)
}
