package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun readMatroskaHeaderIndexForPlatform(bytes: ByteArray, seek: Boolean): LongArray? {
    if (System.getProperty("nuvio.autosync.matroskaheaderindex.rust") != "on") return null
    return DesktopMatroskaHeaderIndex.read(bytes, seek)
}

internal object DesktopMatroskaHeaderIndex {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_matroska_header_index")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun read(bytes: ByteArray, seek: Boolean): LongArray? {
        if (!available || bytes.size > 1024 * 1024) return null
        return try {
            val result = readNative(bytes, seek) ?: return null
            result.takeIf { if (seek) it.size % 2 == 0 else it.size == 1 && it[0] > 0 }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun readNative(bytes: ByteArray, seek: Boolean): LongArray?
}

@OptIn(ExperimentalStdlibApi::class)
internal fun verifyMatroskaHeaderIndexPilot() {
    val before = System.nanoTime()
    val seekHead = "114d9b748e4dbb8b53ab841549a96653ac8103".hexToByteArray()
    val info = "1549a966852ad7b18107".hexToByteArray()
    check(parseMatroskaSeekHeadKotlin(seekHead) == mapOf(0x1549A966L to 3L))
    check(parseMatroskaTimestampScaleKotlin(info) == 7L)
    val enabled = WindowsPilot.engine == "Rust"
    val seek = if (enabled) DesktopMatroskaHeaderIndex.read(seekHead, seek = true) else null
    val scale = if (enabled) DesktopMatroskaHeaderIndex.read(info, seek = false) else null
    if (seek != null && scale != null) {
        check(seek.contentEquals(longArrayOf(0x1549A966L, 3L)) && scale.contentEquals(longArrayOf(7L)))
    }
    WindowsPilot.record("MatroskaHeaderIndex", when {
        seek != null && scale != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
