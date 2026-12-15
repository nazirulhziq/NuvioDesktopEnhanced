package com.nuvio.app.features.autosync

private const val TIMESTAMP = """(?:\d+:)?\d{1,2}:\d{2}(?:[.,]\d+)?"""
private val timingLineRegex = Regex("""^(\s*)($TIMESTAMP)(\s*-->\s*)($TIMESTAMP)(.*)$""")
private val timestampRegex = Regex("""^(?:(\d+):)?(\d{1,2}):(\d{2})(?:([.,])(\d+))?$""")

internal data class AutoSyncTextTimestamp(val ms: Long, val hasHours: Boolean, val separator: Char)
internal data class ArrowTimingSpan(
    val line: Int,
    val startFrom: Int,
    val startTo: Int,
    val endFrom: Int,
    val endTo: Int,
    val start: AutoSyncTextTimestamp,
    val end: AutoSyncTextTimestamp,
)

internal fun parseAutoSyncTextTimestamp(raw: String): AutoSyncTextTimestamp? {
    val match = timestampRegex.matchEntire(raw) ?: return null
    val hoursText = match.groupValues[1]
    val fraction = match.groupValues[5]
    val millis = when (fraction.length) {
        0 -> 0L
        1 -> fraction.toLong() * 100L
        2 -> fraction.toLong() * 10L
        else -> fraction.take(3).toLong()
    }
    val ms = ((hoursText.toLongOrNull() ?: 0L) * 3_600L +
        match.groupValues[2].toLong() * 60L + match.groupValues[3].toLong()) * 1_000L + millis
    return AutoSyncTextTimestamp(ms, hoursText.isNotEmpty(), match.groupValues[4].firstOrNull() ?: ',')
}

internal fun scanArrowTimingKotlin(lines: List<String>): List<ArrowTimingSpan> = buildList {
    lines.forEachIndexed { index, line ->
        val match = timingLineRegex.matchEntire(line) ?: return@forEachIndexed
        val startGroup = match.groups[2] ?: return@forEachIndexed
        val endGroup = match.groups[4] ?: return@forEachIndexed
        val start = parseAutoSyncTextTimestamp(startGroup.value) ?: return@forEachIndexed
        val end = parseAutoSyncTextTimestamp(endGroup.value) ?: return@forEachIndexed
        add(ArrowTimingSpan(index, startGroup.range.first, startGroup.range.last + 1,
            endGroup.range.first, endGroup.range.last + 1, start, end))
    }
}

fun arrowTimingForParity(text: String): List<String> {
    fun style(timestamp: AutoSyncTextTimestamp): Int =
        (if (timestamp.hasHours) 1 else 0) + (if (timestamp.separator == '.') 2 else 0)
    return scanArrowTimingKotlin(text.split('\n')).map {
        listOf(it.line, it.startFrom, it.startTo, it.endFrom, it.endTo, it.start.ms, it.end.ms,
            style(it.start), style(it.end)).joinToString(":")
    }
}

internal data class AssTimingSpan(
    val startFrom: Int,
    val startTo: Int,
    val endFrom: Int,
    val endTo: Int,
    val startMs: Long,
    val endMs: Long,
)

internal fun scanAssTimingKotlin(text: String): List<AssTimingSpan> = buildList {
    var inEvents = false
    var fieldCount = 10
    var startIndex = 1
    var endIndex = 2
    var nextLineStart = 0
    for (line in text.split('\n')) {
        val lineStart = nextLineStart
        nextLineStart += line.length + 1
        val trimmed = line.trim()
        when {
            trimmed.startsWith("[") && trimmed.endsWith("]") ->
                inEvents = trimmed.equals("[Events]", ignoreCase = true)
            inEvents && trimmed.startsWith("Format:", ignoreCase = true) -> {
                val fields = trimmed.substringAfter(':').split(',').map { it.trim() }
                fieldCount = fields.size
                startIndex = fields.indexOfFirst { it.equals("Start", ignoreCase = true) }.takeIf { it >= 0 } ?: 1
                endIndex = fields.indexOfFirst { it.equals("End", ignoreCase = true) }.takeIf { it >= 0 } ?: 2
            }
            inEvents && trimmed.startsWith("Dialogue:", ignoreCase = true) -> {
                val colon = line.indexOf(':')
                val parts = line.substring(colon + 1).split(',', limit = fieldCount)
                if (parts.size <= maxOf(startIndex, endIndex)) continue
                val start = parseAutoSyncTextTimestamp(parts[startIndex].trim()) ?: continue
                val end = parseAutoSyncTextTimestamp(parts[endIndex].trim()) ?: continue
                fun bounds(index: Int): Pair<Int, Int> {
                    var first = lineStart + colon + 1
                    for (i in 0 until index) first += parts[i].length + 1
                    val field = parts[index]
                    return first + field.indexOfFirst { !it.isWhitespace() } to first + field.length
                }
                val (startFrom, startTo) = bounds(startIndex)
                val (endFrom, endTo) = bounds(endIndex)
                add(AssTimingSpan(startFrom, startTo, endFrom, endTo, start.ms, end.ms))
            }
        }
    }
}

fun assTimingForParity(text: String): List<String> {
    val spans = scanAssTimingKotlin(text)
    return spans.map {
        listOf(it.startFrom, it.startTo, it.endFrom, it.endTo, it.startMs, it.endMs).joinToString(":")
    }
}
