package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.roundToLong

internal class SubtitleBoundaryIndex(
    size: Int,
    original: (Int) -> Long,
    adjusted: (Int) -> Long,
) {
    private val boundaries = List(size) { Boundary(original(it), adjusted(it)) }.sortedBy { it.original }
    private data class Boundary(val original: Long, val adjusted: Long)

    fun map(time: Long, scale: Double, intercept: Double): Long {
        var low = 0
        var high = boundaries.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (boundaries[mid].original < time) low = mid + 1 else high = mid
        }

        var best: Boundary? = null
        var bestError = Long.MAX_VALUE
        for (index in (low - 2).coerceAtLeast(0)..(low + 2).coerceAtMost(boundaries.lastIndex)) {
            val candidate = boundaries[index]
            val error = abs(candidate.original - time)
            if (error < bestError) {
                best = candidate
                bestError = error
            }
        }
        if (best != null && bestError <= 500L) return best.adjusted.coerceAtLeast(0L)
        return (time.toDouble() * scale + intercept).roundToLong().coerceAtLeast(0L)
    }
}

internal fun mapSubtitleBoundaryQueriesKotlin(
    count: Int,
    original: (Int, Int) -> Long,
    adjusted: (Int, Int) -> Long,
    queries: LongArray,
    scale: Double,
    intercept: Double,
): LongArray {
    val starts = SubtitleBoundaryIndex(count, { original(it, 0) }, { adjusted(it, 0) })
    val ends = SubtitleBoundaryIndex(count, { original(it, 1) }, { adjusted(it, 1) })
    return LongArray(queries.size) {
        val boundaries = if (it % 2 == 0) starts else ends
        boundaries.map(queries[it], scale, intercept)
    }
}

fun subtitleBoundaryQueriesForParity(cueText: String, queryText: String, scalePermille: Int, offset: Long): List<String> {
    fun parse(text: String) = text.split(',').mapNotNull { it.toLongOrNull() }.toLongArray()
    val cue = parse(cueText)
    val queries = parse(queryText)
    if (cue.size % 4 != 0 || queries.size % 2 != 0) return emptyList()
    return mapSubtitleBoundaryQueriesKotlin(cue.size / 4, { i, k -> cue[i * 4 + k] },
        { i, k -> cue[i * 4 + 2 + k] }, queries, scalePermille / 1000.0, offset.toDouble()).map { it.toString() }
}
