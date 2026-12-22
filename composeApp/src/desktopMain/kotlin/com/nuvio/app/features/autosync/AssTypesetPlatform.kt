package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun markAssTypesetForPlatform(texts: List<String>): BooleanArray? {
    if (texts.size !in 64..100_000 || System.getProperty("nuvio.autosync.asstypeset.rust") != "on") return null
    return DesktopAssTypeset.scan(texts)
}

internal object DesktopAssTypeset {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_ass_typeset")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun scan(texts: List<String>): BooleanArray? {
        if (!available) return null
        val ends = IntArray(texts.size)
        var length = 0
        texts.forEachIndexed { index, text ->
            if (text.length > 4_000_000 - length) return null
            length += text.length
            ends[index] = length
        }
        val chars = CharArray(length)
        texts.forEachIndexed { index, text ->
            text.toCharArray(chars, ends[index] - text.length)
        }
        return try {
            scanNative(chars, ends)?.takeIf { it.size == texts.size }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun scanNative(text: CharArray, ends: IntArray): BooleanArray?
}

internal fun verifyAssTypesetPilot() {
    val examples = listOf("{\\i1}plain", "\\pos \t(", "\\Kf2", "\\t\u00a0(", "\\fax", "\uD800\\kf١", "")
    val texts = List(70) { examples[it % examples.size] }
    val before = System.nanoTime()
    val expected = BooleanArray(texts.size) { assTypesetForParity(texts[it]) }
    check(expected.take(7) == listOf(false, true, true, false, true, false, false))
    val actual = markAssTypesetForPlatform(texts)
    if (actual != null) check(actual.contentEquals(expected))
    WindowsPilot.record("AssTypeset", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
