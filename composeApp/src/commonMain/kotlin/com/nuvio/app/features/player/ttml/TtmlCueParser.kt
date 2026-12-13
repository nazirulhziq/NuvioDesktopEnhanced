package com.nuvio.app.features.player

import kotlin.math.max

internal fun parseTtmlKotlin(text: String): List<SubtitleSyncCue> =
    Regex("""(?is)<p\b([^>]*)>(.*?)</p>""")
        .findAll(text)
        .mapNotNull { match ->
            val attrs = match.groupValues[1]
            val startRaw = attrs.attributeValue("begin")
                ?: attrs.attributeValue("start")
                ?: return@mapNotNull null
            val endRaw = attrs.attributeValue("end")
            val start = parseTtmlTimestamp(startRaw) ?: return@mapNotNull null
            val end = endRaw?.let { parseTtmlTimestamp(it) } ?: (start + 3000L)
            if (end - start <= 0) return@mapNotNull null
            val body = normalizeCueText(
                match.groupValues[2]
                    .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            )
            if (body.isBlank()) null else SubtitleSyncCue(startTimeMs = start, endTimeMs = end, text = body)
        }
        .sortedBy { it.startTimeMs }
        .toList()

private fun parseTtmlTimestamp(raw: String): Long? {
    val cleaned = raw.trim().substringBefore(' ')
    if (cleaned.isBlank()) return null

    parseClockTimeWithFrames(cleaned)?.let { return it }
    parseTimestampMs(cleaned)?.let { return it }

    val match = Regex("""^([0-9]+(?:\.[0-9]+)?)(ms|h|m|s)$""", RegexOption.IGNORE_CASE)
        .matchEntire(cleaned)
        ?: return null
    val value = match.groupValues[1].toDoubleOrNull() ?: return null
    val multiplier = when (match.groupValues[2].lowercase()) {
        "h" -> 3_600_000.0
        "m" -> 60_000.0
        "s" -> 1_000.0
        "ms" -> 1.0
        else -> return null
    }
    return max(0L, (value * multiplier).toLong())
}

private fun parseClockTimeWithFrames(raw: String): Long? {
    val parts = raw.split(':')
    if (parts.size != 4) return null

    val hours = parts[0].toLongOrNull() ?: return null
    val minutes = parts[1].toLongOrNull() ?: return null
    val seconds = parts[2].toLongOrNull() ?: return null
    val frames = parts[3].substringBefore('.').toLongOrNull() ?: return null
    return max(0L, hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + frames * 1_000L / 30L)
}

private fun String.attributeValue(name: String): String? =
    Regex("""\b${Regex.escape(name)}\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.takeIf { it.isNotBlank() }

fun ttmlRowsForParity(text: String): List<String> = buildList {
    parseTtmlKotlin(text).forEach { cue ->
        add(cue.startTimeMs.toString())
        add(cue.endTimeMs.toString())
        add(cue.text)
    }
}
