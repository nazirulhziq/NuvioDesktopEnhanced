package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun groupReferenceTimingsForPlatform(tracks: List<ReferenceTrack>): List<List<ReferenceTrack>>? {
    if (System.getProperty("nuvio.autosync.referenceprep.experimental") != "on") return null
    return DesktopReferenceTiming.group(tracks)
}

internal object DesktopReferenceTiming {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_reference_timing")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun group(tracks: List<ReferenceTrack>): List<List<ReferenceTrack>>? {
        if (!available || tracks.size > 1_000) return null
        if (tracks.size < 2) return if (tracks.isEmpty()) emptyList() else listOf(tracks)
        val lengths = IntArray(tracks.size)
        var total = 0
        tracks.forEachIndexed { index, track ->
            val size = track.cues.size
            if (size > 500_000 - total) return null
            lengths[index] = size
            total += size
        }
        val times = LongArray(total * 2)
        var cursor = 0
        for (track in tracks) {
            for (cue in track.cues) {
                times[cursor++] = cue.startTimeMs
                times[cursor++] = cue.endTimeMs
            }
        }
        val packed = try {
            groupNative(times, lengths)
        } catch (_: LinkageError) {
            null
        } ?: return null
        val seen = BooleanArray(tracks.size)
        var count = 0
        cursor = 0
        return buildList {
            while (cursor < packed.size) {
                val size = packed[cursor++]
                if (size !in 1..minOf(tracks.size - count, packed.size - cursor)) return null
                add(List(size) {
                    val index = packed[cursor++]
                    if (index !in tracks.indices || seen[index]) return null
                    seen[index] = true
                    tracks[index]
                })
                count += size
            }
            if (count != tracks.size) return null
        }
    }

    @JvmStatic
    private external fun groupNative(times: LongArray, lengths: IntArray): IntArray?
}

internal fun verifyReferenceTimingPilot() {
    val before = System.nanoTime()
    val cue = com.nuvio.app.features.player.SubtitleSyncCue(10, 900, "First")
    val left = ReferenceTrack("left", "en", listOf(cue))
    val different = ReferenceTrack("different", "en", listOf(cue.copy(endTimeMs = 950)))
    val right = ReferenceTrack("right", "fr", listOf(cue.copy(text = "Second")))
    val tracks = listOf(left, different, right)
    val expected = groupReferenceTimingsKotlin(tracks, ReferenceTrack::cues)
    check(expected == listOf(listOf(left, right), listOf(different)))
    val enabled = WindowsPilot.engine == "Rust"
    val native = if (enabled) DesktopReferenceTiming.group(tracks) else null
    if (native != null) check(native == expected)
    WindowsPilot.record("ReferenceTiming", when {
        native != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
