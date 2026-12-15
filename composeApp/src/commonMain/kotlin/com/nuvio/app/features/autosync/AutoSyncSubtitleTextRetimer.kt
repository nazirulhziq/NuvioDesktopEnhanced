package com.nuvio.app.features.autosync

/**
 * Applies an AutoSync timeline to a subtitle file's text by rewriting only its timestamps, for
 * players that load the subtitle file themselves (libmpv). Styling, positioning and markup stay
 * untouched, so ASS/SSA keeps rendering through libass.
 *
 * Handles SRT, WebVTT and ASS/SSA. Returns null for any other format, or when the text has no
 * timing to rewrite.
 */
internal object AutoSyncSubtitleTextRetimer {
    private val ttmlRegex = Regex("""<tt[\s>]""", RegexOption.IGNORE_CASE)
    private val assEventsHeaderRegex =
        Regex("""^[ \t]*\[Events\][ \t]*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private const val ASS_DEFAULT_FIELD_COUNT = 10
    private const val ASS_DEFAULT_START_INDEX = 1
    private const val ASS_DEFAULT_END_INDEX = 2
    private const val ASS_MIN_DURATION_MS = 10L

    fun retime(body: String, timeline: AutoSyncTimelineRetimeResult): String? {
        val text = body
            .replace("﻿", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        if (ttmlRegex.containsMatchIn(text.take(512))) return null
        val mapper = AutoSyncTimelineTimeMapper(timeline)
        // Not a prefix sample: embedded [Fonts] or [Graphics] can push [Events] far into the file.
        return if (assEventsHeaderRegex.containsMatchIn(text)) {
            retimeAss(text, mapper)
        } else {
            retimeTimingLines(text, mapper)
        }
    }

    /** SRT and WebVTT: every `start --> end` line, keeping cue settings after the end time. */
    private fun retimeTimingLines(text: String, mapper: AutoSyncTimelineTimeMapper): String? {
        val lines = text.split('\n').toMutableList()
        val spans = scanArrowTimingForPlatform(text) ?: scanArrowTimingKotlin(lines)
        if (spans.isEmpty()) return null
        val entries = spans.map { span ->
            TimingEntry(span, span.start.ms, span.end.ms.coerceAtLeast(span.start.ms + 1L))
        }

        val queries = LongArray(entries.size * 2) { index ->
            val entry = entries[index / 2]
            if (index % 2 == 0) entry.originalStartMs else entry.originalEndMs
        }
        val mapped = mapper.map(queries)
        entries.forEachIndexed { index, entry ->
            entry.startMs = mapped[index * 2]
            entry.endMs = mapped[index * 2 + 1].coerceAtLeast(entry.startMs + 1L)
        }
        clampIntroducedOverlaps(entries)

        entries.forEach { entry ->
            val span = entry.span
            val line = lines[span.line]
            lines[span.line] = line.substring(0, span.startFrom) +
                formatLike(entry.startMs, span.start) +
                line.substring(span.startTo, span.endFrom) +
                formatLike(entry.endMs, span.end) +
                line.substring(span.endTo)
        }
        return lines.joinToString("\n")
    }

    /** A retimed cue that now runs into the next one is cut at its start, as long as the source did not overlap. */
    private fun clampIntroducedOverlaps(entries: List<TimingEntry>) {
        for (index in 0 until entries.lastIndex) {
            val current = entries[index]
            val next = entries[index + 1]
            if (current.originalEndMs > next.originalStartMs) continue
            if (current.endMs > next.startMs && next.startMs > current.startMs) {
                current.endMs = next.startMs
            }
        }
    }

    /** ASS/SSA: the Start and End fields of each Dialogue line in [Events]. */
    private fun retimeAss(text: String, mapper: AutoSyncTimelineTimeMapper): String? {
        val lines = text.split('\n').toMutableList()
        var inEvents = false
        var fieldCount = ASS_DEFAULT_FIELD_COUNT
        var startIndex = ASS_DEFAULT_START_INDEX
        var endIndex = ASS_DEFAULT_END_INDEX
        val entries = ArrayList<AssTimingEntry>()

        for (index in lines.indices) {
            val line = lines[index]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("[") && trimmed.endsWith("]") ->
                    inEvents = trimmed.equals("[Events]", ignoreCase = true)
                inEvents && trimmed.startsWith("Format:", ignoreCase = true) -> {
                    val fields = trimmed.substringAfter(':').split(',').map { it.trim() }
                    fieldCount = fields.size
                    startIndex = fields.indexOfFirst { it.equals("Start", ignoreCase = true) }
                        .takeIf { it >= 0 } ?: ASS_DEFAULT_START_INDEX
                    endIndex = fields.indexOfFirst { it.equals("End", ignoreCase = true) }
                        .takeIf { it >= 0 } ?: ASS_DEFAULT_END_INDEX
                }
                inEvents && trimmed.startsWith("Dialogue:", ignoreCase = true) -> {
                    val colon = line.indexOf(':')
                    val parts = line.substring(colon + 1).split(',', limit = fieldCount).toMutableList()
                    if (parts.size <= maxOf(startIndex, endIndex)) continue
                    val start = parseAutoSyncTextTimestamp(parts[startIndex].trim()) ?: continue
                    val end = parseAutoSyncTextTimestamp(parts[endIndex].trim()) ?: continue
                    entries += AssTimingEntry(index, colon, parts, startIndex, endIndex, start.ms,
                        end.ms.coerceAtLeast(start.ms + 1L))
                }
            }
        }
        if (entries.isEmpty()) return null
        val queries = LongArray(entries.size * 2) { index ->
            val entry = entries[index / 2]
            if (index % 2 == 0) entry.originalStartMs else entry.originalEndMs
        }
        val mapped = mapper.map(queries)
        entries.forEachIndexed { index, entry ->
            val start = mapped[index * 2]
            val end = mapped[index * 2 + 1].coerceAtLeast(start + ASS_MIN_DURATION_MS)
            val parts = entry.parts
            parts[entry.startIndex] = parts[entry.startIndex].leadingWhitespace() + formatAss(start)
            parts[entry.endIndex] = parts[entry.endIndex].leadingWhitespace() + formatAss(end)
            lines[entry.lineIndex] = lines[entry.lineIndex].substring(0, entry.colon + 1) + parts.joinToString(",")
        }
        return lines.joinToString("\n")
    }

    /** `HH:MM:SS,mmm` in the original's style: same decimal separator, hours only if it had them or needs them. */
    private fun formatLike(ms: Long, original: AutoSyncTextTimestamp): String {
        val hours = ms / 3_600_000L
        val minutes = (ms / 60_000L) % 60L
        val seconds = (ms / 1_000L) % 60L
        val millis = ms % 1_000L
        val clock = "${minutes.pad(2)}:${seconds.pad(2)}${original.separator}${millis.pad(3)}"
        return if (original.hasHours || hours > 0L) "${hours.pad(2)}:$clock" else clock
    }

    /** ASS time: `H:MM:SS.CC`, rounded to centiseconds. */
    private fun formatAss(ms: Long): String {
        val centis = (ms + 5L) / 10L
        return "${centis / 360_000L}:${((centis / 6_000L) % 60L).pad(2)}:" +
            "${((centis / 100L) % 60L).pad(2)}.${(centis % 100L).pad(2)}"
    }

    private fun Long.pad(width: Int): String = toString().padStart(width, '0')

    private fun String.leadingWhitespace(): String = takeWhile { it.isWhitespace() }

    private class TimingEntry(
        val span: ArrowTimingSpan,
        val originalStartMs: Long,
        val originalEndMs: Long,
        var startMs: Long = 0,
        var endMs: Long = 0,
    )

    private class AssTimingEntry(
        val lineIndex: Int,
        val colon: Int,
        val parts: MutableList<String>,
        val startIndex: Int,
        val endIndex: Int,
        val originalStartMs: Long,
        val originalEndMs: Long,
    )
}
