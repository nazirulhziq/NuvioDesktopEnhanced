package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun readMatroskaTrackRowsForPlatform(bytes: ByteArray): IntArray? {
    if (System.getProperty("nuvio.autosync.matroskatrackrows.rust") != "on") return null
    return DesktopMatroskaTrackRows.read(bytes)
}

internal object DesktopMatroskaTrackRows {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_matroska_track_rows")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun read(bytes: ByteArray): IntArray? {
        if (!available || bytes.size > 4 * 1024 * 1024) return null
        return try {
            val rows = readNative(bytes) ?: return null
            if (rows.size % MATROSKA_SUBTITLE_TRACK_ROW_WIDTH != 0) return null
            for (row in rows.indices step MATROSKA_SUBTITLE_TRACK_ROW_WIDTH) {
                for (field in row + 2 until row + MATROSKA_SUBTITLE_TRACK_ROW_WIDTH step 2) {
                    val start = rows[field]
                    val length = rows[field + 1]
                    if (start == -1 && length == 0) continue
                    if (start < 0 || length < 0 || start > bytes.size - length) return null
                }
            }
            rows
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun readNative(bytes: ByteArray): IntArray?
}

@OptIn(ExperimentalStdlibApi::class)
internal fun verifyMatroskaTrackRowsPilot() {
    val before = System.nanoTime()
    val tracks = "1654ae6b8dae8bd78101838111536e82656e".hexToByteArray()
    val expected = intArrayOf(1, 1, 16, 2, -1, 0, -1, 0, -1, 0)
    check(readMatroskaTrackRowsKotlin(tracks).contentEquals(expected))
    val enabled = WindowsPilot.engine == "Rust"
    val rows = if (enabled) DesktopMatroskaTrackRows.read(tracks) else null
    if (rows != null) check(rows.contentEquals(expected))
    WindowsPilot.record("MatroskaTrackRows", when {
        rows != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
