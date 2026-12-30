package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException

internal actual fun scanAutoSyncAssForPlatform(text: String, cancellationCheck: (() -> Unit)?): AutoSyncAssRows? {
    if (System.getProperty("nuvio.autosync.assscan.rust") != "on") return null
    return DesktopAutoSyncAssScan.scan(text, cancellationCheck)
}

internal object DesktopAutoSyncAssScan {
    private const val MAX_INPUT_BYTES = 256 * 1024

    private val available by lazy {
        try {
            WindowsPilot.load("autosync_ass_scan")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun scan(text: String, cancellationCheck: (() -> Unit)?): AutoSyncAssRows? {
        if (!available || text.length > MAX_INPUT_BYTES) return null
        cancellationCheck?.invoke()
        val encoded = try {
            text.encodeToByteArray(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return null
        }
        if (encoded.size > MAX_INPUT_BYTES) return null
        val packed = try {
            scanNative(encoded)
        } catch (_: LinkageError) {
            null
        } ?: return null
        cancellationCheck?.invoke()
        val bytes = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN)
        fun readText(): String {
            val length = bytes.int
            if (length < 0 || length > bytes.remaining()) throw BufferUnderflowException()
            val start = bytes.position()
            bytes.position(start + length)
            return packed.decodeToString(start, start + length)
        }
        return try {
            val styleCount = bytes.int
            val eventCount = bytes.int
            if (styleCount !in 0..bytes.remaining() / 12 || eventCount !in 0..bytes.remaining() / 32) return null
            val styles = List(styleCount) { index ->
                if (index % 64 == 0) cancellationCheck?.invoke()
                val name = readText()
                val alignment = bytes.long.takeUnless { it == Long.MIN_VALUE }?.toInt()
                AutoSyncAssStyleRow(name, alignment)
            }
            val events = List(eventCount) { index ->
                if (index % 64 == 0) cancellationCheck?.invoke()
                AutoSyncAssEventRow(bytes.long, bytes.long, readText(), readText(), readText(), readText())
            }
            if (bytes.hasRemaining()) null else AutoSyncAssRows(styles, events)
        } catch (_: BufferUnderflowException) {
            null
        }
    }

    @JvmStatic
    private external fun scanNative(input: ByteArray): ByteArray?
}

internal fun verifyAutoSyncAssScanPilot() {
    val before = System.nanoTime()
    val input = "[V4 Styles]\nFormat: Name, Alignment\nStyle: Signs, 6\n[Events]\nDialogue: 0,0:00:01.25,?,Signs,Speaker,0,0,0,,Cue, text"
    val expected = scanAutoSyncAssKotlin(input)
    check(expected.styles == listOf(AutoSyncAssStyleRow("Signs", 8)))
    check(expected.events.single().endTimeMs == 4_250L && expected.events.single().rawText == "Cue, text")
    val enabled = WindowsPilot.engine == "Rust"
    val rows = if (enabled) DesktopAutoSyncAssScan.scan(input, null) else null
    if (rows != null) check(rows == expected)
    WindowsPilot.record("AutoSyncAssScan", when {
        rows != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
