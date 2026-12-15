package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun groupReferenceTracksForPlatform(tracks: List<LongArray>): IntArray? {
    // The packed arrays pay for crossing JNI on full, long reference batches.
    if (tracks.size != 8 || tracks.sumOf { it.size } < 6_400 ||
        System.getProperty("nuvio.autosync.referencegroups.rust") != "on"
    ) return null
    return DesktopReferenceGroups.group(tracks)
}

internal object DesktopReferenceGroups {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_reference_groups")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun group(tracks: List<LongArray>): IntArray? {
        if (!available) return null
        return try {
            groupNative(tracks.toTypedArray())?.takeIf { it.size == tracks.size }
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    private external fun groupNative(tracks: Array<LongArray>): IntArray?
}

internal fun verifyReferenceGroupsPilot() {
    val tracks = listOf(511L, 1023L, 1022L, 0L, 0L, 0L, 0L, 0L).map { first -> LongArray(800).also { it[0] = first } }
    val before = System.nanoTime()
    val expected = groupReferenceTracksKotlin(tracks)
    check(expected.contentEquals(intArrayOf(0, 0, 2, 3, 4, 5, 6, 7)))
    val actual = groupReferenceTracksForPlatform(tracks)
    if (actual != null) check(actual.contentEquals(expected))
    WindowsPilot.record("ReferenceGroups", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
