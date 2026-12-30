package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun readMp4SamplesForPlatform(bytes: ByteArray, bounds: IntArray): Mp4SampleWalk? {
    if (bytes.size !in 1_024..16_777_216 || System.getProperty("nuvio.autosync.mp4samplewalk.rust") != "on") return null
    val sizeTable = if (bounds[0] >= 0) 0 else 2
    val countOffset = bounds[sizeTable].toLong() + 16L
    val end = bounds[sizeTable + 1]
    if (bounds[sizeTable] < 0 || end > bytes.size || countOffset + 4L > end) return null
    val samples = java.nio.ByteBuffer.wrap(bytes).getInt(countOffset.toInt())
    // Larger tables currently cost more to transfer than they save in the native walker.
    if (samples !in 0..128 && System.getProperty("nuvio.autosync.mp4samplewalk.large") != "on") return null
    return DesktopMp4SampleWalk.walk(bytes, bounds)
}

internal object DesktopMp4SampleWalk {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_mp4_sample_walk")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun walk(bytes: ByteArray, bounds: IntArray): Mp4SampleWalk? {
        if (!available) return null
        val wire = try {
            walkNative(bytes, bounds)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (wire.size < 2 || (wire.size - 2) % 3 != 0) return null
        val count = (wire.size - 2) / 3
        val timestamps = LongArray(count)
        val sizes = IntArray(count)
        val keyFrames = BooleanArray(count)
        for (index in 0 until count) {
            val offset = 2 + index * 3
            timestamps[index] = wire[offset]
            sizes[index] = wire[offset + 1].toInt()
            keyFrames[index] = wire[offset + 2] != 0L
        }
        return Mp4SampleWalk(timestamps, sizes, keyFrames, wire[0], wire[1] != 0L)
    }

    @JvmStatic
    private external fun walkNative(bytes: ByteArray, bounds: IntArray): LongArray?
}

internal fun verifyMp4SampleWalkPilot() {
    val bytes = ByteArray(1024)
    val buffer = java.nio.ByteBuffer.wrap(bytes)
    val bounds = IntArray(16) { -1 }
    fun table(slot: Int, vararg data: Int) {
        bounds[2 * slot] = buffer.position()
        buffer.position(buffer.position() + 12)
        data.forEach { buffer.putInt(it) }
        bounds[2 * slot + 1] = buffer.position()
    }
    table(0, 9, 3)
    table(2, 1, 0)
    table(4, 1, 1, 2, 1)
    table(5, 1, 3, 40)
    val before = System.nanoTime()
    val expected = readMp4SamplesKotlin(bytes, bounds)
    check(expected.timestamps.contentEquals(longArrayOf(0, 40)) && expected.duration == 80L)
    val actual = readMp4SamplesForPlatform(bytes, bounds)
    if (actual != null) {
        check(actual.timestamps.contentEquals(expected.timestamps) && actual.sizes.contentEquals(expected.sizes))
        check(actual.keyFrames.contentEquals(expected.keyFrames) && actual.duration == expected.duration)
    }
    WindowsPilot.record("Mp4SampleWalk", when {
        actual != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
