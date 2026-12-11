package com.nuvio.app.features.livetv

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

internal actual fun parseXmltvGuideForPlatform(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
): LiveTvEpgGuide = DesktopXmltvGuideParser.parse(xml, windowStartMillis, windowEndMillis)

internal object DesktopXmltvGuideParser {
    private val mode = System.getProperty("nuvio.xmltv.guide.rust")
    private val logger = Logger.getLogger(DesktopXmltvGuideParser::class.java.name)
    private val loggedMismatch = AtomicBoolean()
    private val loggedUnavailable = AtomicBoolean()
    private val nativeAvailable by lazy {
        try {
            com.nuvio.app.features.livetv.WindowsPilot.load("xmltv_guide")
            true
        } catch (_: UnsatisfiedLinkError) {
            warnOnce()
            false
        } catch (_: SecurityException) {
            warnOnce()
            false
        }
    }

    fun parse(xml: String, start: Long, end: Long): LiveTvEpgGuide {
        val before = System.nanoTime()
        if (mode != "on" && mode != "shadow") return parseXmltvGuideKotlin(xml, start, end).also { WindowsPilot.record("XMLTV", "Kotlin", before) }
        val native = parseWithRust(xml, start, end)
        if (mode == "on" && native != null) return native.also { WindowsPilot.record("XMLTV", "Rust", before) }
        val original = parseXmltvGuideKotlin(xml, start, end)
        if (native != null && native != original && loggedMismatch.compareAndSet(false, true)) {
            logger.warning("Rust XMLTV guide parser returned a different schedule in shadow mode.")
        }
        WindowsPilot.record("XMLTV", if (native == null) "fallback" else "shadow", before)
        return original
    }

    internal fun parseWithRust(xml: String, start: Long, end: Long): LiveTvEpgGuide? {
        if (!nativeAvailable) return null
        return try {
            parseNative(xml, start, end)?.let { decode(it, start) }
        } catch (_: UnsatisfiedLinkError) {
            warnOnce()
            null
        } catch (_: BufferUnderflowException) {
            warnOnce()
            null
        } catch (_: IllegalArgumentException) {
            warnOnce()
            null
        }
    }

    private fun decode(bytes: ByteArray, windowStart: Long): LiveTvEpgGuide {
        val input = ByteBuffer.wrap(bytes)
        val result = XmltvGuideAccumulator(windowStart)

        fun readString(): String {
            val length = input.int
            require(length in 0..input.remaining())
            val value = String(bytes, input.position(), length, Charsets.UTF_8)
            input.position(input.position() + length)
            return value
        }

        while (input.hasRemaining()) {
            when (input.get().toInt()) {
                1 -> {
                    val key = readString()
                    val count = input.int
                    require(count in 0..input.remaining() / Int.SIZE_BYTES)
                    result.addChannel(key, List(count) { readString() })
                }
                2 -> {
                    val key = readString()
                    val start = input.long
                    val end = input.long
                    result.addProgramme(key, LiveTvEpgProgram(
                        title = readString(),
                        startMillis = start,
                        endMillis = end,
                        description = readString().ifEmpty { null },
                        category = readString().ifEmpty { null },
                    ))
                }
                else -> throw IllegalArgumentException("Unknown XMLTV guide record")
            }
        }
        return result.finish()
    }

    private fun warnOnce() {
        if (loggedUnavailable.compareAndSet(false, true)) {
            logger.warning("Rust XMLTV guide parser is unavailable. Using Kotlin.")
        }
    }

    @JvmStatic
    private external fun parseNative(xml: String, start: Long, end: Long): ByteArray?
}
