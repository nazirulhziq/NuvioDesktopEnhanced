package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun applyMp4SubtitleEditsForPlatform(
    samples: Mp4SampleWalk,
    timescale: Long,
    movieTimescale: Long,
    edits: Mp4EditList?,
): Mp4EditedSamples? {
    if (System.getProperty("nuvio.autosync.mp4edits.rust") != "on") return null
    return DesktopMp4SubtitleEdits.apply(samples, timescale, movieTimescale, edits)
}

internal object DesktopMp4SubtitleEdits {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_mp4_subtitle_edits")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun apply(samples: Mp4SampleWalk, timescale: Long, movieTimescale: Long, edits: Mp4EditList?): Mp4EditedSamples? {
        if (!available || samples.timestamps.size > 1_000_000) return null
        val count = edits?.durations?.size ?: 0
        if (count > 8_192) return null
        val config = LongArray(4 + count * 2)
        config[0] = samples.duration
        config[1] = timescale
        config[2] = movieTimescale
        if (edits != null) {
            config[3] = 1
            for (index in 0 until count) {
                config[4 + index * 2] = edits.durations[index]
                config[5 + index * 2] = edits.mediaTimes[index]
            }
        }
        val result = try {
            applyNative(samples.timestamps, samples.sizes, samples.keyFrames, config)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (result.isEmpty() || result.size % 2 == 0) return null
        val outputSize = (result.size - 1) / 2
        return Mp4EditedSamples(
            LongArray(outputSize) { result[1 + it * 2] },
            IntArray(outputSize) { result[2 + it * 2].toInt() },
            result[0],
        )
    }

    @JvmStatic
    private external fun applyNative(
        timestamps: LongArray,
        sizes: IntArray,
        keyFrames: BooleanArray,
        config: LongArray,
    ): LongArray?
}

internal fun verifyMp4SubtitleEditsPilot() {
    val samples = Mp4SampleWalk(longArrayOf(0, 1000, 2000), intArrayOf(11, 22, 33), booleanArrayOf(true, true, true), 3000, true)
    val edits = Mp4EditList(longArrayOf(200, 1000), longArrayOf(-1, 0))
    val before = System.nanoTime()
    val expected = applyMp4SubtitleEditsKotlin(samples.timestamps, samples.sizes, samples.keyFrames, samples.duration, 1000, 1000, edits)
    check(expected.timestamps.contentEquals(longArrayOf(200_000, 1_200_000)))
    val actual = if (WindowsPilot.engine == "Rust") DesktopMp4SubtitleEdits.apply(samples, 1000, 1000, edits) else null
    if (actual != null) {
        check(actual.timestamps.contentEquals(expected.timestamps) && actual.sizes.contentEquals(expected.sizes))
        check(actual.durationUs == expected.durationUs)
    }
    WindowsPilot.record("Mp4SubtitleEdits", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
