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
        val lines by lazy(LazyThreadSafetyMode.NONE) { text.split('\n') }
        val spans = scanArrowTimingForPlatform(text) ?: scanArrowTimingKotlin(lines)
        if (spans.isEmpty()) return null

        val queries = LongArray(spans.size * 2) { index ->
            val span = spans[index / 2]
            if (index % 2 == 0) span.start.ms else span.end.ms.coerceAtLeast(span.start.ms + 1L)
        }
        val mapped = mapper.map(queries)
        val edits = LongArray(spans.size * ARROW_REWRITE_FIELDS)
        spans.forEachIndexed { index, span ->
            val offset = index * ARROW_REWRITE_FIELDS
            edits[offset] = span.line.toLong()
            edits[offset + 1] = span.startFrom.toLong()
            edits[offset + 2] = span.startTo.toLong()
            edits[offset + 3] = span.endFrom.toLong()
            edits[offset + 4] = span.endTo.toLong()
            edits[offset + 5] = queries[index * 2 + 1]
            edits[offset + 6] = mapped[index * 2]
            edits[offset + 7] = mapped[index * 2 + 1]
            edits[offset + 8] = arrowStyle(span.start)
            edits[offset + 9] = arrowStyle(span.end)
            edits[offset + 10] = queries[index * 2]
        }
        return rewriteArrowOutputForPlatform(text, edits) ?: rewriteArrowOutputKotlin(lines, edits)
    }

    private fun arrowStyle(timestamp: AutoSyncTextTimestamp): Long =
        (if (timestamp.hasHours) 1L else 0L) or (if (timestamp.separator == '.') 2L else 0L)

    /** ASS/SSA: the Start and End fields of each Dialogue line in [Events]. */
    private fun retimeAss(text: String, mapper: AutoSyncTimelineTimeMapper): String? {
        val entries = scanAssTimingForPlatform(text) ?: scanAssTimingKotlin(text)
        if (entries.isEmpty()) return null
        val queries = LongArray(entries.size * 2) { index ->
            val entry = entries[index / 2]
            if (index % 2 == 0) entry.startMs else entry.endMs.coerceAtLeast(entry.startMs + 1L)
        }
        val mapped = mapper.map(queries)
        val edits = LongArray(entries.size * ASS_REWRITE_FIELDS)
        entries.forEachIndexed { index, entry ->
            val offset = index * ASS_REWRITE_FIELDS
            edits[offset] = entry.startFrom.toLong()
            edits[offset + 1] = entry.startTo.toLong()
            edits[offset + 2] = entry.endFrom.toLong()
            edits[offset + 3] = entry.endTo.toLong()
            edits[offset + 4] = mapped[index * 2]
            edits[offset + 5] = mapped[index * 2 + 1]
        }
        return rewriteAssOutputForPlatform(text, edits) ?: rewriteAssOutputKotlin(text, edits)
    }
}
