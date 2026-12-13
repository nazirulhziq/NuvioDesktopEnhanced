package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.max

private const val COARSE_BIN_MS = 500L
private const val DISTINCT_OFFSET_MS = 3_000.0
private const val MAX_PLATEAU_BINS = 6
private const val PLATEAU_SCORE_EPSILON = 0.01

internal class CoarseScoreSweep(val scale: Double, val firstBin: Int, val scores: DoubleArray) {
    fun offset(index: Int): Long = (firstBin.toLong() + index) * COARSE_BIN_MS
}

internal data class CoarseSelection(
    val offset: Long,
    val scale: Double,
    val score: Double,
    val margin: Double,
    val plateauStart: Long,
    val plateauEnd: Long,
)

internal fun selectCoarseTransformKotlin(sweeps: List<CoarseScoreSweep>, targetEndMs: Double): CoarseSelection? {
    var bestSweep = -1
    var bestIndex = -1
    var bestScore = Double.NEGATIVE_INFINITY
    for ((sweepIndex, sweep) in sweeps.withIndex()) {
        for ((index, score) in sweep.scores.withIndex()) {
            if (!score.isNaN() && (bestSweep < 0 || score > bestScore)) {
                bestSweep = sweepIndex
                bestIndex = index
                bestScore = score
            }
        }
    }
    if (bestSweep < 0) return null
    val winner = sweeps[bestSweep]
    val bestOffset = winner.offset(bestIndex)
    val bestEnd = targetEndMs * winner.scale + bestOffset
    var second = Double.NEGATIVE_INFINITY
    for (sweep in sweeps) {
        for ((index, score) in sweep.scores.withIndex()) {
            if (score.isNaN() || score <= second) continue
            val offset = sweep.offset(index)
            val startDifference = abs(bestOffset - offset).toDouble()
            val endDifference = abs(bestEnd - (targetEndMs * sweep.scale + offset))
            if (max(startDifference, endDifference) >= DISTINCT_OFFSET_MS) second = score
        }
    }
    fun plateauEdge(direction: Int): Long {
        var index = bestIndex
        for (step in 1..MAX_PLATEAU_BINS) {
            val next = bestIndex + direction * step
            val score = winner.scores.getOrNull(next) ?: break
            if (score.isNaN() || score < bestScore - PLATEAU_SCORE_EPSILON) break
            index = next
        }
        return winner.offset(index)
    }
    val margin = bestScore - if (second == Double.NEGATIVE_INFINITY) 0.0 else second
    return CoarseSelection(bestOffset, winner.scale, bestScore, margin, plateauEdge(-1), plateauEdge(1))
}

fun coarseTransformForParity(input: String, endText: String): List<String> {
    val end = endText.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return emptyList()
    val sweeps = input.split(';').map { specification ->
        val parts = specification.split(':', limit = 3)
        if (parts.size != 3) return emptyList()
        val scale = parts[0].toDoubleOrNull()?.takeIf { it in 0.94..1.06 } ?: return emptyList()
        val first = parts[1].toIntOrNull()?.takeIf { it in -1_000_000..1_000_000 } ?: return emptyList()
        val scores = parts[2].split(',').map { token ->
            if (token == "-") Double.NaN else token.toDoubleOrNull()?.takeIf { it in 0.0..1.0 } ?: return emptyList()
        }.toDoubleArray()
        CoarseScoreSweep(scale, first, scores)
    }
    if (sweeps.size !in 1..16 || sweeps.any { it.scores.size > 60_000 }) return emptyList()
    val result = selectCoarseTransformKotlin(sweeps, end) ?: return emptyList()
    return listOf(result.offset.toString(), result.scale.toBits().toString(), result.score.toBits().toString(),
        result.margin.toBits().toString(), result.plateauStart.toString(), result.plateauEnd.toString())
}
