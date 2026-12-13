package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.WindowsPilot
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.BufferUnderflowException

internal actual fun parseSrtForPlatform(text: String): List<SubtitleSyncCue>? {
    if (System.getProperty("nuvio.srt.rust") != "on") return null
    val before = System.nanoTime()
    return DesktopSrtParser.parse(text).also {
        WindowsPilot.record("SRT", if (it == null) "fallback" else "Rust", before)
    }
}

internal object DesktopSrtParser {
    private val available by lazy { loadSubtitleCueLibrary("srt_cues") }

    fun parse(text: String): List<SubtitleSyncCue>? {
        if (!available) return null
        return decodeNativeSubtitleCues(text, ::parseNative)
    }

    @JvmStatic
    private external fun parseNative(input: ByteArray): ByteArray?
}

internal fun loadSubtitleCueLibrary(name: String): Boolean =
    try {
        WindowsPilot.load(name)
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

internal fun decodeNativeSubtitleCues(
    text: String,
    parseNative: (ByteArray) -> ByteArray?,
): List<SubtitleSyncCue>? {
    return try {
        val native = parseNative(text.encodeToByteArray(throwOnInvalidSequence = true)) ?: return null
        val data = ByteBuffer.wrap(native)
        buildList {
            while (data.hasRemaining()) {
                val start = data.long
                val end = data.long
                val length = data.int
                require(length in 1..data.remaining())
                val cue = native.decodeToString(data.position(), data.position() + length, throwOnInvalidSequence = true)
                data.position(data.position() + length)
                add(SubtitleSyncCue(startTimeMs = start, endTimeMs = end, text = cue))
            }
        }
    } catch (_: CharacterCodingException) {
        null
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: UnsatisfiedLinkError) {
        null
    }
}
