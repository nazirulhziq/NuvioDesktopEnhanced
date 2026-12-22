package com.nuvio.app.features.autosync

private const val MIN_INDEXED_DIALOGUE_CUES = 20
private const val MIN_DIALOGUE_DURATION_MS = 300L
private const val MAX_DIALOGUE_DURATION_MS = 12_000L
private const val BURST_WINDOW_MS = 1_000L
private const val BURST_MIN_STARTS = 5

internal fun <T> filterIndexedAssDialogueKotlin(
    cues: List<T>,
    startMs: (T) -> Long,
    endMs: (T) -> Long,
    estimatedEnd: (T) -> Boolean,
): List<T> {
    if (cues.size < MIN_INDEXED_DIALOGUE_CUES) return cues
    val sorted = cues.sortedBy(startMs)
    val starts = LongArray(sorted.size) { startMs(sorted[it]) }
    val dialogue = sorted.filterIndexed { index, cue ->
        val duration = endMs(cue) - starts[index]
        if (!estimatedEnd(cue) && duration !in MIN_DIALOGUE_DURATION_MS..MAX_DIALOGUE_DURATION_MS) {
            return@filterIndexed false
        }
        countNearbyStarts(starts, index) < BURST_MIN_STARTS
    }
    return if (dialogue.size < MIN_INDEXED_DIALOGUE_CUES) cues else dialogue
}

private fun countNearbyStarts(starts: LongArray, index: Int): Int {
    val center = starts[index]
    var first = index
    while (first > 0 && center - starts[first - 1] <= BURST_WINDOW_MS) first--
    var last = index
    while (last < starts.lastIndex && starts[last + 1] - center <= BURST_WINDOW_MS) last++
    return last - first + 1
}

fun indexedAssDialogueForParity(raw: String): List<Int> {
    val fields = raw.split(',').mapNotNull { token ->
        token.takeIf { value -> value.all { it in '0'..'9' || it == '+' || it == '-' } }?.toLongOrNull()
    }
    if (fields.size % 3 != 0) return emptyList()
    val indices = List(fields.size / 3) { it }
    return filterIndexedAssDialogueKotlin(indices, { fields[it * 3] }, { fields[it * 3 + 1] }, { fields[it * 3 + 2] != 0L })
}
