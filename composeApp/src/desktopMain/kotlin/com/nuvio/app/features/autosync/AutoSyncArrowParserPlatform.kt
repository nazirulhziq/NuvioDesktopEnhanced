package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.DesktopSrtParser
import com.nuvio.app.features.player.DesktopVttParser
import com.nuvio.app.features.player.SubtitleSyncCue

private const val MIN_NATIVE_CHARS = 1_024
private const val MAX_BATCH_CHARS = 32_768

internal actual fun parseArrowSubtitleForPlatform(
    text: String,
    webVtt: Boolean,
    cancellationCheck: (() -> Unit)?,
): List<SubtitleSyncCue>? {
    if (text.length < MIN_NATIVE_CHARS || System.getProperty("nuvio.autosync.arrowparser.rust") != "on") return null
    // WebVTT can be enabled for testing while the Kotlin path has lower measured latency.
    if (webVtt && System.getProperty("nuvio.autosync.webvttparser.rust") != "on") return null
    return parseArrowSubtitleBatches(text, webVtt, cancellationCheck)
}

private fun parseArrowSubtitleBatches(
    text: String,
    webVtt: Boolean,
    cancellationCheck: (() -> Unit)?,
): List<SubtitleSyncCue>? {
    val cues = ArrayList<SubtitleSyncCue>()
    var start = 0
    while (start < text.length) {
        cancellationCheck?.invoke()
        val limit = start + minOf(text.length - start, MAX_BATCH_CHARS)
        val end = if (limit == text.length) limit else subtitleBatchEnd(text, start, limit) ?: return null
        val batch = if (start == 0 && end == text.length) text else text.substring(start, end)
        val parsed = (if (webVtt) DesktopVttParser.parse(batch) else DesktopSrtParser.parse(batch)) ?: return null
        cues.addAll(parsed)
        start = end
    }
    cancellationCheck?.invoke()
    return cues
}

// Only split at a blank line accepted by both formats. An oversized block uses the Kotlin parser.
private fun subtitleBatchEnd(text: String, start: Int, limit: Int): Int? {
    var newline = text.lastIndexOf('\n', limit - 1)
    while (newline > start) {
        var previous = newline - 1
        while (previous > start && text[previous] in " \t\u000b\u000c") previous--
        if (text[previous] == '\n') return newline + 1
        newline = text.lastIndexOf('\n', previous)
    }
    return null
}

internal fun verifyAutoSyncArrowParserPilot() {
    val srt = (1..80).joinToString("\n\n") {
        "$it\n00:01,025 --> 00:02,050\n<i>Subtitle</i> &amp; 文"
    }
    val vtt = "WEBVTT\n\n" + (1..80).joinToString("\n \t\n") {
        "cue-$it\n00:01.025 --> 00:02.050 align:start\n<i>Subtitle</i> &amp; 文"
    }
    val expected = List(80) { SubtitleSyncCue(1_025, 2_050, "Subtitle & 文") }
    val before = System.nanoTime()
    val rustSrt = parseArrowSubtitleForPlatform(srt, webVtt = false, cancellationCheck = null)
    val rustVtt = if (WindowsPilot.engine == "Rust") {
        parseArrowSubtitleBatches(vtt, webVtt = true, cancellationCheck = null)
    } else {
        null
    }
    check((rustSrt ?: AutoSyncSubtitleCueParser.parse(srt, "sample.srt")) == expected)
    check((rustVtt ?: AutoSyncSubtitleCueParser.parse(vtt, "sample.vtt")) == expected)
    WindowsPilot.record("AutoSyncArrowParser", when {
        rustSrt != null && rustVtt != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
