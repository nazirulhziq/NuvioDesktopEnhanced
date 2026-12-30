package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun decodeMatroskaCueRowsForPlatform(bytes: ByteArray, tracks: IntArray): LongArray? {
    if (bytes.size !in 512..8_388_608 || tracks.size > 1_024 ||
        System.getProperty("nuvio.autosync.matroskacuerows.rust") != "on"
    ) return null
    return DesktopMatroskaCueRows.decode(bytes, tracks)
}

internal object DesktopMatroskaCueRows {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_matroska_cue_rows")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun decode(bytes: ByteArray, tracks: IntArray): LongArray? {
        if (!available) return null
        return try {
            decodeNative(bytes, tracks)?.takeIf { it.size % 3 == 0 }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun decodeNative(bytes: ByteArray, tracks: IntArray): LongArray?
}

internal fun verifyMatroskaCueRowsPilot() {
    val point = byteArrayOf(
        0xbb.toByte(), 0x8b.toByte(), 0xb7.toByte(), 0x86.toByte(),
        0xf7.toByte(), 0x81.toByte(), 2, 0xb2.toByte(), 0x81.toByte(), 10,
        0xb3.toByte(), 0x81.toByte(), 51,
    )
    val payloadSize = point.size * 50
    val bytes = ByteArray(6 + payloadSize)
    byteArrayOf(0x1c, 0x53, 0xbb.toByte(), 0x6b, (0x40 or (payloadSize shr 8)).toByte(), payloadSize.toByte()).copyInto(bytes)
    repeat(50) { point.copyInto(bytes, 6 + it * point.size) }
    val tracks = intArrayOf(2)
    val before = System.nanoTime()
    val expected = decodeMatroskaCueRowsKotlin(bytes, tracks)
    check(expected?.size == 150 && expected.take(3) == listOf(2L, 51L, 10L))
    val actual = decodeMatroskaCueRowsForPlatform(bytes, tracks)
    if (actual != null) check(actual.contentEquals(expected))
    WindowsPilot.record("MatroskaCueRows", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
