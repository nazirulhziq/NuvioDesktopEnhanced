package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun findMatroskaMarkerOffsetsForPlatform(bytes: ByteArray, marker: ByteArray): IntArray? {
    if (bytes.size !in 32_768..4_194_304 || marker.size !in 1..8 ||
        System.getProperty("nuvio.autosync.matroskamarker.rust") != "on"
    ) return null
    return DesktopMatroskaMarker.search(bytes, marker)
}

internal object DesktopMatroskaMarker {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_matroska_marker")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun search(bytes: ByteArray, marker: ByteArray): IntArray? {
        if (!available) return null
        return try {
            searchNative(bytes, marker)
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun searchNative(bytes: ByteArray, marker: ByteArray): IntArray?
}

internal fun verifyMatroskaMarkerPilot() {
    val probe = ByteArray(65_536)
    val marker = byteArrayOf(0x1c, 0x53, 0xbb.toByte(), 0x6b)
    marker.copyInto(probe, destinationOffset = 3)
    marker.copyInto(probe, destinationOffset = probe.size - marker.size)
    val before = System.nanoTime()
    val expected = findMatroskaMarkerOffsetsKotlin(probe, marker)
    check(expected.contentEquals(intArrayOf(3, 65_532)))
    val actual = findMatroskaMarkerOffsetsForPlatform(probe, marker)
    if (actual != null) check(actual.contentEquals(expected))
    WindowsPilot.record("MatroskaMarker", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
