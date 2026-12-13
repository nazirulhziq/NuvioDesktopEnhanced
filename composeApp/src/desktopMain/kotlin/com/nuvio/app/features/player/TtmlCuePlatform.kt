package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun parseTtmlForPlatform(text: String): List<SubtitleSyncCue>? {
    if (System.getProperty("nuvio.ttml.rust") != "on") return null
    val before = System.nanoTime()
    return DesktopTtmlParser.parse(text).also {
        WindowsPilot.record("TTML", if (it == null) "fallback" else "Rust", before)
    }
}

internal object DesktopTtmlParser {
    private val available by lazy { loadSubtitleCueLibrary("ttml_cues") }

    fun parse(text: String): List<SubtitleSyncCue>? {
        if (!available) return null
        return decodeNativeSubtitleCues(text, ::parseNative)
    }

    @JvmStatic
    private external fun parseNative(input: ByteArray): ByteArray?
}
