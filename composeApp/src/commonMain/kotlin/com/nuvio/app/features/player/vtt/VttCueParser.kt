package com.nuvio.app.features.player

internal fun parseVttKotlin(text: String): List<SubtitleSyncCue> {
    val lines = text
        .lines()
        .map { it.trimEnd() }

    val cues = mutableListOf<SubtitleSyncCue>()
    var cursor = 0

    while (cursor < lines.size) {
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
        val cueText = normalizeCueText(textParts.joinToString("\n"))
        if (cueText.isNotBlank()) {
            cues += SubtitleSyncCue(startTimeMs = startTimeMs, endTimeMs = endTimeMs, text = cueText)
        }
        cursor = i + 1
    }

    return cues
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

fun vttRowsForParity(text: String): List<String> = buildList {
    parseVttKotlin(text).forEach { cue ->
        add(cue.startTimeMs.toString())
        add(cue.endTimeMs.toString())
        add(cue.text)
    }
}
