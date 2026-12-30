package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import kotlin.math.max

private val timestampRegex = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})([.,](\d+))?""")
private const val CANCELLATION_CHECK_INTERVAL = 64

internal typealias AutoSyncTtmlCue = SubtitleSyncCue

internal fun parseAutoSyncTtmlKotlin(
    text: String,
    cancellationCheck: (() -> Unit)? = null,
): List<AutoSyncTtmlCue> {
    val frameRate = parseTtmlFrameRate(text)
    var cancellationCounter = 0
    val cues = Regex("""(?is)<p\b([^>]*)>(.*?)</p>""")
        .findAll(text)
        .mapNotNull { match ->
            checkCancellation(cancellationCounter++, cancellationCheck)
            val attrs = match.groupValues[1]
            val startRaw = attrs.attributeValue("begin")
                ?: attrs.attributeValue("start")
                ?: return@mapNotNull null
            val endRaw = attrs.attributeValue("end")
            val start = parseTtmlTimestamp(startRaw, frameRate) ?: return@mapNotNull null
            val end = endRaw?.let { parseTtmlTimestamp(it, frameRate) } ?: (start + 3000L)
            if (end - start <= 0) return@mapNotNull null
            val body = match.groupValues[2]
                .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            AutoSyncTtmlCue(startTimeMs = start, endTimeMs = end, text = body)
        }
        .toList()
    cancellationCheck?.invoke()
    return cues.sortedBy { it.startTimeMs }
}

private fun parseTtmlFrameRate(text: String): Double {
    val rootAttributes = Regex("""(?is)<tt\b([^>]*)>""")
        .find(text)
        ?.groupValues
        ?.getOrNull(1)
        .orEmpty()
    val baseFrameRate =
        rootAttributes.attributeValue("ttp:frameRate")?.toDoubleOrNull()
            ?: rootAttributes.attributeValue("frameRate")?.toDoubleOrNull()
            ?: 30.0
    val multiplierRaw =
        rootAttributes.attributeValue("ttp:frameRateMultiplier")
            ?: rootAttributes.attributeValue("frameRateMultiplier")
    val multiplier = multiplierRaw
        ?.trim()
        ?.split(Regex("""\s+"""))
        ?.takeIf { it.size == 2 }
        ?.let { parts ->
            val numerator = parts[0].toDoubleOrNull()
            val denominator = parts[1].toDoubleOrNull()
            if (numerator != null && denominator != null && denominator > 0.0) {
                numerator / denominator
            } else {
                null
            }
        }
        ?: 1.0
    val effective = baseFrameRate * multiplier
    return effective.takeIf { it.isFinite() && it > 0.0 } ?: 30.0
}

private fun parseTtmlTimestamp(raw: String, frameRate: Double): Long? {
    val cleaned = raw.trim().substringBefore(' ')
    if (cleaned.isBlank()) return null

    parseClockTimeWithFrames(cleaned, frameRate)?.let { return it }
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

private fun parseClockTimeWithFrames(raw: String, frameRate: Double): Long? {
    if (!frameRate.isFinite() || frameRate <= 0.0) return null
    val parts = raw.split(':')
    if (parts.size != 4) return null

    val hours = parts[0].toLongOrNull() ?: return null
    val minutes = parts[1].toLongOrNull() ?: return null
    val seconds = parts[2].toLongOrNull() ?: return null
    val frames = parts[3].toDoubleOrNull() ?: return null
    val frameMs = frames * 1_000.0 / frameRate
    return max(
        0L,
        (hours * 3_600_000.0 + minutes * 60_000.0 + seconds * 1_000.0 + frameMs).toLong(),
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

private fun String.attributeValue(name: String): String? =
    Regex("""\b${Regex.escape(name)}\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.takeIf { it.isNotBlank() }

fun autoSyncTtmlForParity(raw: String, ignored: String): List<String> {
    if (ignored.isNotEmpty()) return emptyList()
    return parseAutoSyncTtmlKotlin(raw).flatMap { cue ->
        listOf(cue.startTimeMs.toString(), cue.endTimeMs.toString(), cue.text)
    }
}
