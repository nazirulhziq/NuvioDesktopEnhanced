package com.nuvio.app.features.player


private val timestampRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})([.,](\d+))?""")

internal fun parseSrtKotlin(text: String): List<SubtitleSyncCue> {
    val blocks = text.split(Regex("""\n\s*\n"""))
    val cues = mutableListOf<SubtitleSyncCue>()
    for (block in blocks) {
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
        val cueText = normalizeCueText(textLines.joinToString("\n"))
        if (cueText.isBlank()) continue
        cues += SubtitleSyncCue(startTimeMs = startTimeMs, endTimeMs = endTimeMs, text = cueText)
    }
    return cues
}

internal fun parseStartEndTimeMs(timingLine: String): Pair<Long, Long>? {
    val parts = timingLine.split("-->")
    if (parts.size != 2) return null
    val startTimeMs = parseTimestampMs(parts[0].trim().substringBefore(' ')) ?: return null
    val endTimeMs = parseTimestampMs(parts[1].trim().substringBefore(' ')) ?: return null
    return startTimeMs to endTimeMs
}

internal fun parseTimestampMs(rawTimestamp: String): Long? {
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

internal fun normalizeCueText(text: String): String {
    return text
        .replace(Regex("""<(?:\d+:)?\d{1,2}:\d{2}(?:[.,]\d+)?>"""), "")
        .replace(Regex("""</?[a-zA-Z0-9._-]+(?: [^>]*)?>"""), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .lines()
        .map { it.replace(Regex("""[ \t]+"""), " ").trim() }
        .filter { it.isNotBlank() }
        .joinToString("\n")
}

fun srtRowsForParity(text: String): List<String> = buildList {
    parseSrtKotlin(text).forEach { cue ->
        add(cue.startTimeMs.toString())
        add(cue.endTimeMs.toString())
        add(cue.text)
    }
}
