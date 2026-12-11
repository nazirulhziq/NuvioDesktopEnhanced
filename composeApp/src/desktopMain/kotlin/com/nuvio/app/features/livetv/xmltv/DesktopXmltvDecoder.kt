package com.nuvio.app.features.livetv.xmltv

import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

internal object DesktopXmltvDecoder {
    private val logger = Logger.getLogger(DesktopXmltvDecoder::class.java.name)
    private val reported = AtomicBoolean()
    private val nativeProblemReported = AtomicBoolean()
    private val mode = System.getProperty("nuvio.xmltv.rust")
    private val nativeAvailable by lazy {
        try {
            com.nuvio.app.features.livetv.WindowsPilot.load("xmltv_entities")
            true
        } catch (_: UnsatisfiedLinkError) {
            logger.warning("Rust XMLTV decoder library unavailable. Using the Kotlin decoder.")
            false
        } catch (_: SecurityException) {
            logger.warning("Rust XMLTV decoder library could not be loaded. Using the Kotlin decoder.")
            false
        }
    }

    fun decode(value: String): String {
        if (mode != "on" && mode != "shadow") return decodeXmlEntities(value)
        if ('&' !in value) return value
        val before = if (reported.get()) 0L else System.nanoTime()
        val native = if (nativeAvailable) {
            try {
                decodeNative(value.toCharArray())?.concatToString()
            } catch (_: UnsatisfiedLinkError) {
                if (nativeProblemReported.compareAndSet(false, true)) {
                    logger.warning("Rust XMLTV decoder entry point unavailable. Using the Kotlin decoder.")
                }
                null
            }
        } else {
            null
        }
        if (native != null && mode == "on") {
            if (reported.compareAndSet(false, true)) com.nuvio.app.features.livetv.WindowsPilot.record("entities", "Rust", before)
            return native
        }
        val original = decodeXmlEntities(value)
        if (native != null && native != original && nativeProblemReported.compareAndSet(false, true)) {
            logger.warning("Rust XMLTV decoder returned different text in shadow mode.")
        }
        return original
    }

    @JvmStatic
    private external fun decodeNative(input: CharArray): CharArray?
}
