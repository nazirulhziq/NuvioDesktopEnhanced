package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

internal data class FineOffset(val bin: Int, val score: Double)

internal fun selectFineOffsetKotlin(
    reference: ActivityScoreTimeline,
    target: ActivityScoreTimeline,
    referenceStarts: LongArray,
    targetStarts: LongArray,
    scale: Double,
    firstBin: Int,
    count: Int,
    cancellationCheck: (() -> Unit)?,
): FineOffset? {
    val scores = DoubleArray(count) { Double.NaN }
    var best = -1
    for (i in scores.indices) {
        cancellationCheck?.invoke()
        val score = scoreActivityOffsetKotlin(reference, target, firstBin + i) ?: continue
        scores[i] = score
        if (best < 0 || score > scores[best]) best = i
    }
    if (best < 0) return null
    var chosen = best
    var agreement = -1.0
    for (i in scores.indices) {
        val score = scores[i]
        if (score.isNaN() || score < scores[best] - 0.005) continue
        cancellationCheck?.invoke()
        val onsets = onsetAgreement(referenceStarts, targetStarts, scale, (firstBin + i) * 100L)
        if (onsets > agreement || (onsets == agreement && score > scores[chosen])) {
            chosen = i
            agreement = onsets
        }
    }
    return FineOffset(firstBin + chosen, scores[chosen])
}

private fun onsetAgreement(reference: LongArray, target: LongArray, scale: Double, intercept: Long): Double {
    var agreement = 0.0
    var cursor = 0
    for (start in target) {
        val mapped = (start * scale).roundToLong() + intercept
        while (cursor < reference.size && reference[cursor] < mapped - 250L) cursor++
        if (cursor == reference.size) break
        var nearest = Long.MAX_VALUE
        var index = cursor
        while (index < reference.size && reference[index] <= mapped + 250L) {
            nearest = min(nearest, abs(reference[index] - mapped))
            index++
        }
        if (nearest <= 250L) agreement += (250L - nearest).toDouble() / 250.0
    }
    return agreement
}

fun fineOffsetForParity(ref: String, target: String, refStarts: String, targetStarts: String,
    scale: Double, first: Int, count: Int): List<String> {
    if (ref.length > 4096 || target.length > 4096 || scale !in 0.94..1.06 ||
        first !in -1_000_000..1_000_000 || count !in 1..128) return emptyList()
    fun starts(text: String): LongArray? {
        if (text.isEmpty()) return LongArray(0)
        return text.split(',').map { it.toLongOrNull()?.takeIf { start -> start in 0L..28_800_000L }
            ?: return null }.toLongArray()
    }
    val result = selectFineOffsetKotlin(activityFromFixture(ref), activityFromFixture(target),
        starts(refStarts) ?: return emptyList(), starts(targetStarts) ?: return emptyList(),
        scale, first, count, null) ?: return emptyList()
    return listOf(result.bin.toString(), result.score.toBits().toString())
}
