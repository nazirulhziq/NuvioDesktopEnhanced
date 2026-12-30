package com.nuvio.app.features.autosync

import kotlin.math.abs

internal data class ReferenceRankRow(
    val promoted: Boolean,
    val affinity: Double,
    val suitability: Double,
    val sdh: Boolean,
    val key: String,
)

internal fun orderReferenceRowsKotlin(rows: List<ReferenceRankRow>): List<Int> =
    rows.indices.sortedWith(
        compareByDescending<Int> { rows[it].promoted }
            .thenByDescending { rows[it].affinity }
            .thenByDescending { rows[it].suitability }
            .thenBy { rows[it].sdh }
            .thenBy { rows[it].key },
    )

internal fun deduplicateReferenceRowsKotlin(starts: LongArray, texts: IntArray): List<Int> {
    val sorted = starts.indices.sortedBy { starts[it] }
    val output = ArrayList<Int>(starts.size)
    for (row in sorted) {
        val previous = output.lastOrNull()
        if (previous != null && abs(starts[previous] - starts[row]) <= 125L &&
            (texts[previous] == 0 || texts[row] == 0 || texts[previous] == texts[row])
        ) {
            if (texts[previous] == 0 && texts[row] != 0) output[output.lastIndex] = row
        } else {
            output += row
        }
    }
    return output
}

fun referencePreparationForParity(raw: String, mode: String): List<Long> {
    fun numbers(str: String) = str.split(',').mapNotNull { it.toLongOrNull() }
    return when (mode) {
        "dedup" -> {
            val values = numbers(raw)
            if (values.size % 2 != 0) return emptyList()
            val starts = LongArray(values.size / 2) { values[it * 2] }
            val texts = IntArray(starts.size) { values[it * 2 + 1].toInt() }
            deduplicateReferenceRowsKotlin(starts, texts).map(Int::toLong)
        }
        "rank" -> {
            val rows = raw.split(';').map { row ->
                val fields = numbers(row)
                if (fields.size < 4 || fields.drop(4).any { it !in 0..65535 }) return emptyList()
                ReferenceRankRow(
                    fields[0] != 0L, Double.fromBits(fields[1]), Double.fromBits(fields[2]),
                    fields[3] != 0L, fields.drop(4).map { it.toInt().toChar() }.joinToString(""),
                )
            }
            orderReferenceRowsKotlin(rows).map(Int::toLong)
        }
        else -> emptyList()
    }
}
