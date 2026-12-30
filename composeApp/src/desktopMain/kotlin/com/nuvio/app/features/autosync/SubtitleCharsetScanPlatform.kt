package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun scanSubtitleCharsetForPlatform(bytes: ByteArray, offset: Int, length: Int, mode: Int): IntArray? {
    if (System.getProperty("nuvio.autosync.charsetscan.rust") != "on") return null
    return DesktopSubtitleCharsetScan.scan(bytes, offset, length, mode)
}

internal object DesktopSubtitleCharsetScan {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_charset_scan")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun scan(bytes: ByteArray, offset: Int, length: Int, mode: Int): IntArray? {
        if (!available || length > 4 * 1024 * 1024) return null
        return try {
            val result = scanNative(bytes, offset, length, mode) ?: return null
            if (mode == 2) {
                if (result.size != 17 || result[0] !in 0..length || result[1] !in 0..length - result[0]) return null
            } else if (result.size != 1 || result[0] !in 0..1) {
                return null
            }
            result
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun scanNative(bytes: ByteArray, offset: Int, length: Int, mode: Int): IntArray?
}

@OptIn(ExperimentalStdlibApi::class)
internal fun verifySubtitleCharsetScanPilot() {
    val before = System.nanoTime()
    val bytes = "41cfc1c541".hexToByteArray()
    val expected = intArrayOf(0, 3, 0, 3, 3, 0, 0, 0, 0, 0, 0, 3, 0, 3, 0, 1, 0)
    val enabled = WindowsPilot.engine == "Rust"
    val actual = if (enabled) DesktopSubtitleCharsetScan.scan(bytes, 1, 3, 2) else null
    if (actual != null) {
        check(actual.contentEquals(expected))
        check(DesktopSubtitleCharsetScan.scan(bytes, 1, 3, 1)?.singleOrNull() == 1)
        check(DesktopSubtitleCharsetScan.scan(bytes, 1, 3, 0)?.singleOrNull() == 0)
    }
    WindowsPilot.record("SubtitleCharsetScan", when {
        actual != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
