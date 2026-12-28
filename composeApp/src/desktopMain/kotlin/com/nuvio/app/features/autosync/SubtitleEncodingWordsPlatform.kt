package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun countSubtitleEncodingWordsForPlatform(text: String): Long? {
    if (text.length !in 4_096..4_000_000 || System.getProperty("nuvio.autosync.encodingwords.rust") != "on") return null
    return DesktopSubtitleEncodingWords.count(text)
}

internal object DesktopSubtitleEncodingWords {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_encoding_words")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    // Use the runtime's UTF-16 letter classification, including its Unicode version.
    private val letters by lazy {
        LongArray(1_024).also { table ->
            for (unit in 0..0xffff) {
                if (unit.toChar().isLetter()) {
                    table[unit / 64] = table[unit / 64] or (1L shl (unit % 64))
                }
            }
        }
    }

    fun count(text: String): Long? {
        if (!available) return null
        return try {
            countNative(text.toCharArray(), letters).takeIf { it >= 0 }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun countNative(text: CharArray, letters: LongArray): Long
}

internal fun verifySubtitleEncodingWordsPilot() {
    val text = "éé\u00a0éé\téé\u000b123 ascii 中文 \uD800\n".repeat(200)
    val before = System.nanoTime()
    val expected = countSubtitleEncodingWordsKotlin(text)
    check((expected ushr 32).toInt() == 800 && expected.toInt() == 200)
    val actual = countSubtitleEncodingWordsForPlatform(text)
    if (actual != null) check(actual == expected)
    WindowsPilot.record("SubtitleEncodingWords", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
