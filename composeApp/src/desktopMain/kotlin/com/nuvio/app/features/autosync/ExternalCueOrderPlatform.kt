package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun normalizeExternalCuesForPlatform(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue>? {
    if (cues.size !in 128..100_000 || System.getProperty("nuvio.autosync.externalcueorder.rust") != "on") return null
    // The JNI path pays off when sorting is needed or the cue list is large.
    if (cues.size < 2_048) {
        var previous = Long.MIN_VALUE
        var ordered = true
        for (cue in cues) {
            if (cue.startTimeMs < previous) {
                ordered = false
                break
            }
            previous = cue.startTimeMs
        }
        if (ordered) return null
    }
    return DesktopExternalCueOrder.normalize(cues)
}

internal object DesktopExternalCueOrder {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_external_cue_order")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun normalize(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue>? {
        if (!available) return null
        val times = LongArray(cues.size * 2)
        val ends = IntArray(cues.size)
        var length = 0
        cues.forEachIndexed { index, cue ->
            if (cue.text.length > 4_000_000 - length) return null
            length += cue.text.length
            ends[index] = length
            times[index * 2] = cue.startTimeMs
            times[index * 2 + 1] = cue.endTimeMs
        }
        val chars = CharArray(length)
        cues.forEachIndexed { index, cue ->
            cue.text.toCharArray(chars, ends[index] - cue.text.length)
        }
        val indices = try {
            normalizeNative(times, chars, ends)
        } catch (_: LinkageError) {
            null
        } ?: return null
        return indices.map { cues[it] }
    }

    @JvmStatic
    private external fun normalizeNative(times: LongArray, chars: CharArray, ends: IntArray): IntArray?
}

internal fun verifyExternalCueOrderPilot() {
    val regular = List(130) { SubtitleSyncCue(it * 1000L, it * 1000L + 100L, "cue $it") }
    val cues = regular.reversed() + regular[0] + regular[0].copy(text = "\uD800") + regular[0].copy(text = "\uDFFF")
    val before = System.nanoTime()
    val expected = normalizeExternalCuesKotlin(cues, SubtitleSyncCue::startTimeMs, SubtitleSyncCue::endTimeMs, SubtitleSyncCue::text)
    check(expected.size == 132 && expected.take(3).map { it.text } == listOf("cue 0", "\uD800", "\uDFFF"))
    val actual = normalizeExternalCuesForPlatform(cues)
    if (actual != null) check(actual == expected)
    WindowsPilot.record("ExternalCueOrder", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
