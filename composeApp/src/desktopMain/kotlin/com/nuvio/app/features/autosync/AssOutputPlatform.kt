package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun rewriteAssOutputForPlatform(text: String, edits: LongArray): String? {
    if (System.getProperty("nuvio.autosync.assoutput.rust") != "on") return null
    return DesktopAssOutput.rewrite(text, edits)
}

internal object DesktopAssOutput {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_ass_output")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun rewrite(text: String, edits: LongArray): String? {
        if (!available) return null
        return try {
            rewriteNative(text.toCharArray(), edits)?.concatToString()
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun rewriteNative(text: CharArray, edits: LongArray): CharArray?
}

internal fun verifyAssOutputPilot() {
    val text = "阿\uD800x\uDFFFz"
    val edits = longArrayOf(2, 3, 2, 3, 5, 5)
    val before = System.nanoTime()
    val expected = rewriteAssOutputKotlin(text, edits)
    check(expected == "阿\uD8000:00:00.02\uDFFFz")
    val actual = rewriteAssOutputForPlatform(text, edits)
    if (actual != null) check(actual == expected)
    WindowsPilot.record("AssOutput", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
