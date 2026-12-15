package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun scanArrowTimingForPlatform(text: String): List<ArrowTimingSpan>? {
    if (System.getProperty("nuvio.autosync.arrowtiming.rust") != "on") return null
    return DesktopArrowTiming.scan(text)
}

internal object DesktopArrowTiming {
    private const val FIELDS = 9
    val available by lazy {
        try {
            WindowsPilot.load("autosync_arrow_timing")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun scan(text: String): List<ArrowTimingSpan>? {
        if (!available || text.length > 4_000_000) return null
        val wire = try {
            scanNative(text.toCharArray())
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (wire.size % FIELDS != 0) return null
        return List(wire.size / FIELDS) { index ->
            val i = index * FIELDS
            ArrowTimingSpan(
                line = wire[i].toInt(),
                startFrom = wire[i + 1].toInt(),
                startTo = wire[i + 2].toInt(),
                endFrom = wire[i + 3].toInt(),
                endTo = wire[i + 4].toInt(),
                start = decode(wire[i + 5], wire[i + 7]),
                end = decode(wire[i + 6], wire[i + 8]),
            )
        }
    }

    private fun decode(ms: Long, style: Long): AutoSyncTextTimestamp =
        AutoSyncTextTimestamp(ms, style and 1L != 0L, if (style and 2L != 0L) '.' else ',')

    @JvmStatic
    private external fun scanNative(text: CharArray): LongArray?
}

internal fun verifyArrowTimingPilot() {
    val text = "WEBVTT\n\n 00:01.2 --> 00:02,043 align:start 🟢\nDialogue\n00:01 --> 00:02\u2028"
    val before = System.nanoTime()
    val native = scanArrowTimingForPlatform(text)
    val expected = scanArrowTimingKotlin(text.split('\n'))
    check(expected.single().end.ms == 2_043L)
    if (native != null) check(native == expected)
    WindowsPilot.record("ArrowTiming", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}

internal actual fun scanAssTimingForPlatform(text: String): List<AssTimingSpan>? {
    if (System.getProperty("nuvio.autosync.asstiming.rust") != "on") return null
    return DesktopAssTiming.scan(text)
}

internal object DesktopAssTiming {
    private const val FIELDS = 6

    fun scan(text: String): List<AssTimingSpan>? {
        if (!DesktopArrowTiming.available || text.length > 4_000_000) return null
        val wire = try {
            scanNative(text.toCharArray())
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (wire.size % FIELDS != 0) return null
        return List(wire.size / FIELDS) { index ->
            val offset = index * FIELDS
            AssTimingSpan(wire[offset].toInt(), wire[offset + 1].toInt(), wire[offset + 2].toInt(),
                wire[offset + 3].toInt(), wire[offset + 4], wire[offset + 5])
        }
    }

    @JvmStatic
    private external fun scanNative(text: CharArray): LongArray?
}

internal fun verifyAssTimingPilot() {
    val text = "[Fonts]\nnot an event\n[Events]\nFormat: Text, End, Start\n" +
        "Dialogue: Hello 🟢, 0:00:02.50 ,  0:00:01.20  \n"
    val before = System.nanoTime()
    val native = scanAssTimingForPlatform(text)
    val kotlin = scanAssTimingKotlin(text)
    val expected = kotlin.single()
    check(expected.startMs == 1_200L && expected.endMs == 2_500L && expected.startFrom > expected.endFrom)
    if (native != null) check(native == kotlin)
    WindowsPilot.record("AssTiming", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
