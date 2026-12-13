package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun parseVttForPlatform(text: String): List<SubtitleSyncCue>? {
    if (System.getProperty("nuvio.vtt.rust") != "on") return null
    val before = System.nanoTime()
    return DesktopVttParser.parse(text).also {
        WindowsPilot.record("WebVTT", if (it == null) "fallback" else "Rust", before)
    }
}

internal object DesktopVttParser {
    private val available by lazy { loadSubtitleCueLibrary("webvtt_cues") }

    fun parse(text: String): List<SubtitleSyncCue>? {
        if (!available) return null
        return decodeNativeSubtitleCues(text, ::parseNative)
    }

    @JvmStatic
    private external fun parseNative(input: ByteArray): ByteArray?
}
