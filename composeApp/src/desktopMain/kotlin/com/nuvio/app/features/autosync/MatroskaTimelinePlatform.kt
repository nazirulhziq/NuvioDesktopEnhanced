package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun assembleMatroskaTimelineForPlatform(
    rows: LongArray,
    tracks: List<MatroskaCueTrack>,
    timestampScaleNs: Long,
): Map<Int, IndexedSubtitleTimeline>? {
    if (System.getProperty("nuvio.autosync.matroskatimeline.rust") != "on") return null
    return DesktopMatroskaTimeline.assemble(rows, tracks, timestampScaleNs)
}

internal object DesktopMatroskaTimeline {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_matroska_timeline")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun assemble(rows: LongArray, tracks: List<MatroskaCueTrack>, scale: Long): Map<Int, IndexedSubtitleTimeline>? {
        if (!available || rows.size > 3_000_000 || tracks.size > 1024) return null
        val settings = IntArray(tracks.size * 2)
        tracks.forEachIndexed { index, track ->
            settings[index * 2] = track.number
            settings[index * 2 + 1] =
                (if (track.isPgs) 1 else 0) or (if (track.forced) 2 else 0) or (if (track.commentary) 4 else 0)
        }
        val packed = try {
            assembleNative(rows, settings, scale)
        } catch (_: LinkageError) {
            null
        } ?: return null
        var index = 0
        val output = LinkedHashMap<Int, IndexedSubtitleTimeline>()
        while (index < packed.size) {
            if (packed.size - index < 2) return null
            val track = packed[index++].toInt()
            val count = packed[index++]
            if (count !in 0L..((packed.size - index) / 3).toLong()) return null
            val cues = ArrayList<SubtitleSyncCue>(count.toInt())
            val estimatedEnds = HashSet<Long>()
            repeat(count.toInt()) {
                val start = packed[index++]
                cues += SubtitleSyncCue(start, packed[index++], "")
                when (packed[index++]) {
                    1L -> estimatedEnds += start
                    0L -> Unit
                    else -> return null
                }
            }
            if (output.put(track, IndexedSubtitleTimeline(cues, estimatedEnds)) != null) return null
        }
        return output
    }

    @JvmStatic
    private external fun assembleNative(rows: LongArray, tracks: IntArray, scale: Long): LongArray?
}

internal fun verifyMatroskaTimelinePilot() {
    val before = System.nanoTime()
    val rows = longArrayOf(1, 0, -1, 1, 80, -1, 1, 100, -1, 1, 130, -1)
    val tracks = listOf(MatroskaCueTrack(1, isPgs = true, forced = false, commentary = false))
    val expected = assembleMatroskaTimelineKotlin(rows, tracks, 1_000_000)
    check(expected[1]?.cues == listOf(SubtitleSyncCue(0, 80, ""), SubtitleSyncCue(100, 130, "")))
    val enabled = WindowsPilot.engine == "Rust"
    val result = if (enabled) DesktopMatroskaTimeline.assemble(rows, tracks, 1_000_000) else null
    if (result != null) check(result == expected)
    WindowsPilot.record("MatroskaTimeline", when {
        result != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
