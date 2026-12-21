package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun rewriteArrowOutputForPlatform(text: String, edits: LongArray): String? {
    if (System.getProperty("nuvio.autosync.arrowoutput.rust") != "on") return null
    return DesktopArrowOutput.rewrite(text, edits)
}

internal object DesktopArrowOutput {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_arrow_output")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun rewrite(text: String, edits: LongArray): String? {
        if (text.length > 4_000_000 || edits.size > ARROW_REWRITE_FIELDS * 100_000 || !available) return null
        return try {
            rewriteNative(text.toCharArray(), edits)?.concatToString()
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun rewriteNative(text: CharArray, edits: LongArray): CharArray?
}

internal fun verifyArrowOutputPilot() {
    val text = "  a -> b align:start 🟢\n\uD800\n  a -> b\n"
    val edits = longArrayOf(
        0, 2, 3, 7, 8, 300, 1000, 5000, 0, 2, 200,
        2, 2, 3, 7, 8, 900, 3000, 3100, 1, 0, 300,
    )
    val before = System.nanoTime()
    val expected = rewriteArrowOutputKotlin(text.split('\n'), edits)
    check(expected == "  00:01,000 -> 00:03.000 align:start 🟢\n\uD800\n  00:00:03,000 -> 00:03,100\n")
    val actual = rewriteArrowOutputForPlatform(text, edits)
    if (actual != null) check(actual == expected)
    WindowsPilot.record("ArrowOutput", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
