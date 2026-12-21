package com.nuvio.app.features.autosync

// Line index, line-relative start/end ranges, original end, mapped start/end, both clock styles, and the original start.
internal const val ARROW_REWRITE_FIELDS = 11

internal fun rewriteArrowOutputKotlin(lines: List<String>, edits: LongArray): String {
    val output = lines.toMutableList()
    for (offset in edits.indices step ARROW_REWRITE_FIELDS) {
        val index = edits[offset].toInt()
        val line = output[index]
        val start = edits[offset + 6]
        var end = edits[offset + 7].coerceAtLeast(start + 1L)
        val next = offset + ARROW_REWRITE_FIELDS
        if (next < edits.size && edits[offset + 5] <= edits[next + 10]) {
            val nextStart = edits[next + 6]
            if (end > nextStart && nextStart > start) end = nextStart
        }
        output[index] = line.substring(0, edits[offset + 1].toInt()) +
            formatArrowOutputTime(start, edits[offset + 8]) +
            line.substring(edits[offset + 2].toInt(), edits[offset + 3].toInt()) +
            formatArrowOutputTime(end, edits[offset + 9]) +
            line.substring(edits[offset + 4].toInt())
    }
    return output.joinToString("\n")
}

private fun formatArrowOutputTime(ms: Long, style: Long): String {
    fun Long.pad(width: Int): String = toString().padStart(width, '0')
    val hours = ms / 3_600_000L
    val minutes = (ms / 60_000L) % 60L
    val seconds = (ms / 1_000L) % 60L
    val millis = ms % 1_000L
    val separator = if (style and 2L != 0L) '.' else ','
    val clock = "${minutes.pad(2)}:${seconds.pad(2)}$separator${millis.pad(3)}"
    return if (style and 1L != 0L || hours > 0L) "${hours.pad(2)}:$clock" else clock
}

// Standalone entry point for the migration recorder. Production spans come from the timing scanner.
fun arrowOutputForParity(text: String, editText: String): List<String> {
    val lines = text.split('\n')
    val edits = editText.split(',').mapNotNull { part ->
        part.takeIf { digits -> digits.all { it in '0'..'9' || it == '+' || it == '-' } }?.toLongOrNull()
    }.toLongArray()
    if (edits.size % ARROW_REWRITE_FIELDS != 0) return emptyList()
    var previousLine = -1L
    for (offset in edits.indices step ARROW_REWRITE_FIELDS) {
        val line = edits[offset]
        if (line <= previousLine || line >= lines.size) return emptyList()
        val startFrom = edits[offset + 1]
        val startTo = edits[offset + 2]
        val endFrom = edits[offset + 3]
        val endTo = edits[offset + 4]
        if (startFrom < 0 || startTo < startFrom || endFrom < startTo ||
            endTo < endFrom || endTo > lines[line.toInt()].length
        ) return emptyList()
        previousLine = line
    }
    return listOf(rewriteArrowOutputKotlin(lines, edits))
}
