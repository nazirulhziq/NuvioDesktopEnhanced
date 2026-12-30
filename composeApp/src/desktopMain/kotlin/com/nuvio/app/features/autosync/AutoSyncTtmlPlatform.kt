package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.decodeNativeSubtitleCues

internal actual fun parseAutoSyncTtmlForPlatform(
    text: String,
    cancellationCheck: (() -> Unit)?,
): List<AutoSyncTtmlCue>? {
    if (System.getProperty("nuvio.autosync.ttmlparser.rust") != "on") return null
    return DesktopAutoSyncTtml.parse(text, cancellationCheck)
}

internal object DesktopAutoSyncTtml {
    private const val MAX_INPUT_BYTES = 256 * 1024

    private val available by lazy {
        try {
            WindowsPilot.load("autosync_ttml_parser")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun parse(text: String, cancellationCheck: (() -> Unit)?): List<AutoSyncTtmlCue>? {
        if (!available || text.length > MAX_INPUT_BYTES) return null
        cancellationCheck?.invoke()
        val cues = decodeNativeSubtitleCues(text, ::parseNative)
        cancellationCheck?.invoke()
        return cues
    }

    @JvmStatic
    private external fun parseNative(input: ByteArray): ByteArray?
}

internal fun verifyAutoSyncTtmlPilot() {
    val before = System.nanoTime()
    val raw = "<tt ttp:frameRate='24' ttp:frameRateMultiplier='1 2'><p begin='00:00:01:3'>Cue<br /><i>text</i></p></tt>"
    val expected = parseAutoSyncTtmlKotlin(raw)
    check(expected == listOf(AutoSyncTtmlCue(1250, 4250, "Cue\n<i>text</i>")))
    val enabled = WindowsPilot.engine == "Rust"
    val actual = if (enabled) DesktopAutoSyncTtml.parse(raw, null) else null
    if (actual != null) check(actual == expected)
    WindowsPilot.record("AutoSyncTtml", when {
        actual != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
