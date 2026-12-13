package com.nuvio.app.features.player

private val defaultAssFormatFields = listOf(
    "Layer",
    "Start",
    "End",
    "Style",
    "Name",
    "MarginL",
    "MarginR",
    "MarginV",
    "Effect",
    "Text",
)

internal fun parseAssKotlin(text: String): List<SubtitleSyncCue> {
    var inEventsSection = false
    var formatFields: List<String>? = null

    return text.lines()
        .mapNotNull { rawLine ->
            val line = rawLine.trim()
            when {
                line.equals("[Events]", ignoreCase = true) -> {
                    inEventsSection = true
                    null
                }
                line.startsWith("[") && line.endsWith("]") -> {
                    inEventsSection = false
                    null
                }
                inEventsSection && line.startsWith("Format:", ignoreCase = true) -> {
                    formatFields = line.substringAfter(':')
                        .split(',')
                        .map { it.trim() }
                    null
                }
                inEventsSection && line.startsWith("Dialogue:", ignoreCase = true) ->
                    parseAssDialogue(line.substringAfter(':'), formatFields)
                else -> null
            }
        }
        .sortedBy { it.startTimeMs }
}

private fun parseAssDialogue(payload: String, formatFields: List<String>?): SubtitleSyncCue? {
    val fields = formatFields.orEmpty()
    val parts = payload
        .split(',', limit = fields.ifEmpty { defaultAssFormatFields }.size)
        .map { it.trim() }
    val startIndex = fields.indexOfField("Start").takeIf { it >= 0 } ?: 1
    val endIndex = fields.indexOfField("End").takeIf { it >= 0 } ?: 2
    val textIndex = fields.indexOfField("Text").takeIf { it >= 0 } ?: 9

    if (parts.size <= startIndex || parts.size <= textIndex) return null
    val start = parseTimestampMs(parts[startIndex]) ?: return null
    val end = parts.getOrNull(endIndex)?.let { parseTimestampMs(it) } ?: (start + 3000L)
    if (end - start <= 0) return null
    val body = normalizeCueText(
        parts[textIndex]
            .replace(Regex("""\{[^}]*}"""), "")
            .replace("\\N", "\n")
            .replace("\\n", "\n")
            .replace("\\h", " ")
    )
    return if (body.isBlank()) null else SubtitleSyncCue(startTimeMs = start, endTimeMs = end, text = body)
}

private fun List<String>.indexOfField(name: String): Int =
    indexOfFirst { it.equals(name, ignoreCase = true) }

fun assRowsForParity(text: String): List<String> = buildList {
    parseAssKotlin(text).forEach { cue ->
        add(cue.startTimeMs.toString())
        add(cue.endTimeMs.toString())
        add(cue.text)
    }
}
