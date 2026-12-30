package com.nuvio.app.features.autosync

private val timestampRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})([.,](\d+))?""")
private const val CANCELLATION_CHECK_INTERVAL = 64

internal typealias AutoSyncAssStyleRow = AutoSyncAssDialogueFilter.Style
internal typealias AutoSyncAssEventRow = AutoSyncAssDialogueFilter.Event
internal data class AutoSyncAssRows(val styles: List<AutoSyncAssStyleRow>, val events: List<AutoSyncAssEventRow>)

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

/** Dialogue only ([AutoSyncAssDialogueFilter]): signs, karaoke and titles differ between releases. */
internal fun scanAutoSyncAssKotlin(
    text: String,
    cancellationCheck: (() -> Unit)? = null,
): AutoSyncAssRows {
    var section = ""
    var formatFields: List<String>? = null
    var styleFormatFields: List<String>? = null
    var cancellationCounter = 0
    val styles = mutableListOf<AutoSyncAssStyleRow>()
    val events = mutableListOf<AutoSyncAssEventRow>()

    for (rawLine in text.lines()) {
        checkCancellation(cancellationCounter++, cancellationCheck)
        val line = rawLine.trim()
        when {
            line.startsWith("[") && line.endsWith("]") -> section = line.lowercase()
            section == "[events]" && line.startsWith("Format:", ignoreCase = true) ->
                formatFields = parseAssFormat(line)
            section == "[events]" && line.startsWith("Dialogue:", ignoreCase = true) ->
                parseAssDialogue(line.substringAfter(':'), formatFields)?.let { events += it }
            section.contains("styles") && line.startsWith("Format:", ignoreCase = true) ->
                styleFormatFields = parseAssFormat(line)
            section.contains("styles") && line.startsWith("Style:", ignoreCase = true) ->
                parseAssStyle(
                    payload = line.substringAfter(':'),
                    formatFields = styleFormatFields,
                    legacySsa = section == "[v4 styles]",
                )?.let { styles += it }
        }
    }
    cancellationCheck?.invoke()
    return AutoSyncAssRows(styles, events)
}

private fun parseAssFormat(line: String): List<String> =
    line.substringAfter(':')
        .split(',')
        .map { it.trim() }

private fun parseAssStyle(
    payload: String,
    formatFields: List<String>?,
    legacySsa: Boolean,
): AutoSyncAssStyleRow? {
    val fields = formatFields.orEmpty()
    val parts = payload.split(',').map { it.trim() }
    val nameIndex = fields.indexOfField("Name").takeIf { it >= 0 } ?: 0
    val alignmentIndex = fields.indexOfField("Alignment")
    val name = parts.getOrNull(nameIndex)?.takeIf { it.isNotEmpty() } ?: return null
    val alignment = parts.getOrNull(alignmentIndex)?.toIntOrNull()
    // SSA v4 numbers alignment 1-3 bottom, 5-7 top, 9-11 middle; ASS uses the numpad.
    val numpadAlignment = when {
        alignment == null || !legacySsa -> alignment
        alignment in 5..7 -> alignment + 2
        alignment in 9..11 -> alignment - 5
        else -> alignment
    }
    return AutoSyncAssStyleRow(name = name, alignment = numpadAlignment)
}

private fun parseAssDialogue(payload: String, formatFields: List<String>?): AutoSyncAssEventRow? {
    val fields = formatFields.orEmpty()
    val parts = payload
        .split(',', limit = fields.ifEmpty { defaultAssFormatFields }.size)
        .map { it.trim() }
    val startIndex = fields.indexOfField("Start").takeIf { it >= 0 } ?: 1
    val endIndex = fields.indexOfField("End").takeIf { it >= 0 } ?: 2
    val styleIndex = fields.indexOfField("Style").takeIf { it >= 0 } ?: 3
    val nameIndex = fields.indexOfField("Name").takeIf { it >= 0 } ?: 4
    val effectIndex = fields.indexOfField("Effect").takeIf { it >= 0 } ?: 8
    val textIndex = fields.indexOfField("Text").takeIf { it >= 0 } ?: 9

    if (parts.size <= startIndex || parts.size <= textIndex) return null
    val start = parseTimestampMs(parts[startIndex]) ?: return null
    val end = parts.getOrNull(endIndex)?.let { parseTimestampMs(it) } ?: (start + 3000L)
    if (end - start <= 0) return null
    return AutoSyncAssEventRow(
        startTimeMs = start,
        endTimeMs = end,
        style = parts.getOrNull(styleIndex).orEmpty(),
        name = parts.getOrNull(nameIndex).orEmpty(),
        effect = parts.getOrNull(effectIndex).orEmpty(),
        rawText = parts[textIndex],
    )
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

private fun List<String>.indexOfField(name: String): Int =
    indexOfFirst { it.equals(name, ignoreCase = true) }


fun autoSyncAssScanForParity(raw: String, ignored: String): List<String> {
    if (ignored.isNotEmpty()) return emptyList()
    val rows = scanAutoSyncAssKotlin(raw)
    return buildList {
        for (row in rows.styles) {
            add("style")
            add(row.name)
            add(row.alignment?.toString().orEmpty())
        }
        for (row in rows.events) {
            add("event")
            add(row.startTimeMs.toString())
            add(row.endTimeMs.toString())
            add(row.style)
            add(row.name)
            add(row.effect)
            add(row.rawText)
        }
    }
}
