package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun parseAssForPlatform(text: String): List<SubtitleSyncCue>? {
    if (System.getProperty("nuvio.ass.rust") != "on") return null
    val before = System.nanoTime()
    return DesktopAssParser.parse(text).also {
        WindowsPilot.record("ASS", if (it == null) "fallback" else "Rust", before)
    }
}

internal object DesktopAssParser {
    private val available by lazy { loadSubtitleCueLibrary("ass_cues") }

    fun parse(text: String): List<SubtitleSyncCue>? {
        if (!available) return null
        return decodeNativeSubtitleCues(text, ::parseNative)
    }

    @JvmStatic
    private external fun parseNative(input: ByteArray): ByteArray?
}
