package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun normalizeCueTextBatchForPlatform(texts: List<String>): List<String>? {
    if (texts.size !in 32..MAX_CUE_TEXT_BATCH_SIZE || System.getProperty("nuvio.autosync.cuetext.rust") != "on") return null
    return DesktopCueText.normalize(texts)
}

internal object DesktopCueText {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_cue_text")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun normalize(texts: List<String>): List<String>? {
        if (!available) return null
        val ends = cueTextBatchBoundaries(texts) ?: return null
        val chars = CharArray(ends.lastOrNull() ?: 0)
        texts.forEachIndexed { index, text ->
            text.toCharArray(chars, ends[index] - text.length)
        }
        val output = try {
            normalizeNative(chars, ends)
        } catch (_: LinkageError) {
            null
        } ?: return null
        return unpackCueTextBatch(chars, output, texts.size)
    }

    @JvmStatic
    private external fun normalizeNative(text: CharArray, ends: IntArray): IntArray?
}

internal fun verifyCueTextPilot() {
    val inputs = List(64) { if (it % 2 == 0) "<1:12.0><i>🟢</i> &amp;lt;\t文" else "<b>  </b>" }
    val before = System.nanoTime()
    val expected = normalizeCueTextBatchKotlin(inputs)
    check(expected.take(2) == listOf("🟢 < 文", ""))
    val actual = normalizeCueTextBatchForPlatform(inputs)
    if (actual != null) check(actual == expected)
    WindowsPilot.record("CueText", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
