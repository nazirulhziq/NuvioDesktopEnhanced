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
