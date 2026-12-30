package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

/**
 * AutoSync's subtitle cue parser (SRT, WebVTT, ASS/SSA and TTML), with cooperative cancellation
 * for long files. SRT and WebVTT share the desktop Rust parser when it is available.
 */
internal object AutoSyncSubtitleCueParser {
    private val timestampRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})([.,](\d+))?""")
    private const val CANCELLATION_CHECK_INTERVAL = 64
    private val assOverrideBlockRegex = Regex("""\{[^}]*\}""")
    private val assEventsHeaderRegex =
        Regex("""^[ \t]*\[Events\][ \t]*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    fun parse(text: String, sourceUrl: String? = null): List<SubtitleSyncCue> =
        parse(
            text = text,
            sourceUrl = sourceUrl,
            cancellationCheck = null,
        )

    internal fun parse(
        text: String,
        sourceUrl: String?,
        cancellationCheck: (() -> Unit)?,
    ): List<SubtitleSyncCue> {
        cancellationCheck?.invoke()
        val cleanedText = cleanText(text)
        cancellationCheck?.invoke()
        val format = detectSubtitleFormat(sourceUrl, cleanedText)
        if (format == SubtitleFormatHint.Srt || format == SubtitleFormatHint.WebVtt) {
            parseArrowSubtitleForPlatform(
                cleanedText,
                webVtt = format == SubtitleFormatHint.WebVtt,
                cancellationCheck,
            )?.let { return it }
        }
        val parsed = when (format) {
            SubtitleFormatHint.WebVtt -> parseVtt(cleanedText, cancellationCheck)
            SubtitleFormatHint.Ass -> parseAss(cleanedText, cancellationCheck)
            SubtitleFormatHint.Ttml -> parseAutoSyncTtmlForPlatform(cleanedText, cancellationCheck)
                ?: parseAutoSyncTtmlKotlin(cleanedText, cancellationCheck)
            SubtitleFormatHint.Srt -> parseSrt(cleanedText, cancellationCheck)
        }
        return normalizeParsedCueBatches(
            parsed,
            SubtitleSyncCue::text,
            { cue, text -> cue.copy(text = text) },
            cancellationCheck,
            ::normalizeCueTextBatchForPlatform,
        )
    }

    private fun cleanText(rawText: String): String =
        rawText
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

    private enum class SubtitleFormatHint {
        Srt,
        WebVtt,
        Ass,
        Ttml,
    }

    private fun detectSubtitleFormat(sourceUrl: String?, text: String): SubtitleFormatHint {
        val sourcePath = sourceUrl
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.lowercase()
            .orEmpty()

        return when {
            sourcePath.endsWith(".vtt") || sourcePath.endsWith(".webvtt") || text.trimStart().startsWith("WEBVTT") ->
                SubtitleFormatHint.WebVtt
            sourcePath.endsWith(".ass") || sourcePath.endsWith(".ssa") ||
                assEventsHeaderRegex.containsMatchIn(text) ->
                SubtitleFormatHint.Ass
            sourcePath.endsWith(".ttml") || sourcePath.endsWith(".dfxp") || sourcePath.endsWith(".xml") ||
                Regex("""<tt[\s>]""", RegexOption.IGNORE_CASE).containsMatchIn(text.take(512)) ->
                SubtitleFormatHint.Ttml
            else -> SubtitleFormatHint.Srt
        }
    }

    private fun parseSrt(
        text: String,
        cancellationCheck: (() -> Unit)? = null,
    ): List<SubtitleSyncCue> {
        val blocks = text.split(Regex("""\n\s*\n"""))
        val cues = mutableListOf<SubtitleSyncCue>()
        var cancellationCounter = 0
        for (block in blocks) {
            checkCancellation(cancellationCounter++, cancellationCheck)
            val lines = block
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue

            var index = 0
            if (lines[index].all { it.isDigit() } && index + 1 < lines.size) {
                index++
            }
            val timing = lines.getOrNull(index) ?: continue
            if (!timing.contains("-->")) continue
            val (startTimeMs, endTimeMs) = parseStartEndTimeMs(timing) ?: continue
            if (endTimeMs - startTimeMs <= 0) continue
            val textLines = lines.drop(index + 1)
            val cueText = textLines.joinToString("\n")
            if (cueText.isBlank()) continue
            cues += SubtitleSyncCue(startTimeMs = startTimeMs, endTimeMs = endTimeMs, text = cueText)
        }
        return cues
    }

    private fun parseVtt(
        text: String,
        cancellationCheck: (() -> Unit)? = null,
    ): List<SubtitleSyncCue> {
        val lines = text
            .lines()
            .map { it.trimEnd() }

        val cues = mutableListOf<SubtitleSyncCue>()
        var cursor = 0
        var cancellationCounter = 0

        while (cursor < lines.size) {
            checkCancellation(cancellationCounter++, cancellationCheck)
            val line = lines[cursor].trim()
            if (line.isBlank()) {
                cursor++
                continue
            }
            if (line.startsWith("WEBVTT")) {
                cursor++
                continue
            }
            if (isWebVttMetadataBlockHeader(line)) {
                val nextLine = lines.getOrNull(cursor + 1)?.trim().orEmpty()
                if (nextLine.isEmpty() || !nextLine.contains("-->")) {
                    cursor = skipWebVttBlock(lines, cursor + 1)
                    continue
                }
            }

            var timingLine = line
            var textStart = cursor + 1
            if (!timingLine.contains("-->")) {
                timingLine = lines.getOrNull(cursor + 1)?.trim().orEmpty()
                textStart = cursor + 2
            }
            if (!timingLine.contains("-->")) {
                cursor++
                continue
            }

            val (startTimeMs, endTimeMs) = parseStartEndTimeMs(timingLine) ?: run {
                cursor++
                continue
            }
            if (endTimeMs - startTimeMs <= 0) {
                cursor++
                continue
            }

            val textParts = mutableListOf<String>()
            var i = textStart
            while (i < lines.size && lines[i].isNotBlank()) {
                textParts += lines[i].trim()
                i++
            }
            cues += SubtitleSyncCue(startTimeMs = startTimeMs, endTimeMs = endTimeMs, text = textParts.joinToString("\n"))
            cursor = i + 1
        }

        return cues
    }

    /** Dialogue only ([AutoSyncAssDialogueFilter]): signs, karaoke and titles differ between releases. */
    private fun parseAss(
        text: String,
        cancellationCheck: (() -> Unit)? = null,
    ): List<SubtitleSyncCue> {
        val (styles, events) = scanAutoSyncAssForPlatform(text, cancellationCheck)
            ?: scanAutoSyncAssKotlin(text, cancellationCheck)
        return AutoSyncAssDialogueFilter.dialogueEvents(events, styles)
            .map { event ->
                val body = event.rawText
                    .replace(assOverrideBlockRegex, "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " ")
                SubtitleSyncCue(startTimeMs = event.startTimeMs, endTimeMs = event.endTimeMs, text = body)
            }
            .sortedBy { it.startTimeMs }
    }

    private fun isWebVttMetadataBlockHeader(line: String): Boolean {
        return line == "STYLE" ||
            line == "REGION" ||
            line == "NOTE" ||
            line.startsWith("NOTE ") ||
            line.startsWith("NOTE\t")
    }

    private fun skipWebVttBlock(lines: List<String>, start: Int): Int {
        var cursor = start
        while (cursor < lines.size && lines[cursor].isNotBlank()) {
            cursor++
        }
        return if (cursor < lines.size) cursor + 1 else cursor
    }

    private fun parseStartEndTimeMs(timingLine: String): Pair<Long, Long>? {
        val parts = timingLine.split("-->")
        if (parts.size != 2) return null
        val startTimeMs = parseTimestampMs(parts[0].trim().substringBefore(' ')) ?: return null
        val endTimeMs = parseTimestampMs(parts[1].trim().substringBefore(' ')) ?: return null
        return startTimeMs to endTimeMs
    }

    private fun parseTimestampMs(rawTimestamp: String): Long? {
        val match = timestampRegex.matchEntire(rawTimestamp.trim()) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: 0L
        val minutes = match.groupValues[2].toLongOrNull() ?: 0L
        val seconds = match.groupValues[3].toLongOrNull() ?: 0L
        val millisRaw = match.groupValues[5]
        val millis = when (millisRaw.length) {
            0 -> 0L
            1 -> "${millisRaw}00".toLong()
            2 -> "${millisRaw}0".toLong()
            else -> millisRaw.take(3).toLongOrNull() ?: 0L
        }
        return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis
    }

    private fun checkCancellation(
        index: Int,
        cancellationCheck: (() -> Unit)?,
    ) {
        if (
            cancellationCheck != null &&
            index % CANCELLATION_CHECK_INTERVAL == 0
        ) {
            cancellationCheck()
        }
    }

}
