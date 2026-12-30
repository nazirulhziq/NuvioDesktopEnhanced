package com.nuvio.app.features.autosync

private const val MICROS_PER_SECOND = 1_000_000L

internal data class Mp4EditList(val durations: LongArray, val mediaTimes: LongArray)
internal data class Mp4EditedSamples(val timestamps: LongArray, val sizes: IntArray, val durationUs: Long)

internal fun applyMp4SubtitleEditsKotlin(
    timestamps: LongArray,
    sizes: IntArray,
    keyFrames: BooleanArray,
    duration: Long,
    timescale: Long,
    movieTimescale: Long,
    edits: Mp4EditList?,
): Mp4EditedSamples {

    var durationUs = scaleMp4SubtitleTimestamp(duration, MICROS_PER_SECOND, timescale)

    if (edits == null) {
        for (i in timestamps.indices) {
            timestamps[i] = scaleMp4SubtitleTimestamp(timestamps[i], MICROS_PER_SECOND, timescale)
        }
        return Mp4EditedSamples(timestamps, sizes, durationUs)
    }

    if (edits.durations.size == 1 && edits.durations[0] == 0L) {
        // An edit with zero duration includes every sample, shifted by its media time.
        val editStartTime = edits.mediaTimes[0]
        for (i in timestamps.indices) {
            timestamps[i] = scaleMp4SubtitleTimestamp(timestamps[i] - editStartTime, MICROS_PER_SECOND, timescale)
        }
        durationUs = scaleMp4SubtitleTimestamp(duration - editStartTime, MICROS_PER_SECOND, timescale)
        return Mp4EditedSamples(timestamps, sizes, durationUs)
    }

    val editCount = edits.durations.size
    var editedSampleCount = 0
    val startIndices = IntArray(editCount)
    val endIndices = IntArray(editCount)
    for (i in 0 until editCount) {
        val editMediaTime = edits.mediaTimes[i]
        if (editMediaTime != -1L) {
            val editDuration = scaleMp4SubtitleTimestamp(edits.durations[i], timescale, movieTimescale)
            startIndices[i] = binarySearchFloor(timestamps, editMediaTime, inclusive = true, stayInBounds = true)
            // Text keeps a sample that starts exactly at the end of an edit.
            endIndices[i] = binarySearchCeil(timestamps, editMediaTime + editDuration, inclusive = false, stayInBounds = false)

            val initialStartIndex = startIndices[i]
            while (startIndices[i] >= 0 && !keyFrames[startIndices[i]]) {
                startIndices[i]--
            }
            if (startIndices[i] < 0) {
                startIndices[i] = initialStartIndex
                while (startIndices[i] < endIndices[i] && !keyFrames[startIndices[i]]) {
                    startIndices[i]++
                }
            }
            editedSampleCount += endIndices[i] - startIndices[i]
        }
    }

    val editedSizes = IntArray(editedSampleCount)
    val editedTimestamps = LongArray(editedSampleCount)
    var pts = 0L
    var sampleIndex = 0
    for (i in 0 until editCount) {
        val editMediaTime = edits.mediaTimes[i]
        // An empty edit (media time -1) keeps start = end = 0, so it only advances pts.
        for (j in startIndices[i] until endIndices[i]) {
            val ptsUs = scaleMp4SubtitleTimestamp(pts, MICROS_PER_SECOND, movieTimescale)
            val timeInSegmentUs = scaleMp4SubtitleTimestamp(timestamps[j] - editMediaTime, MICROS_PER_SECOND, timescale)
            editedTimestamps[sampleIndex] = ptsUs + timeInSegmentUs
            editedSizes[sampleIndex] = sizes[j]
            sampleIndex++
        }
        pts += edits.durations[i]
    }
    val editedDurationUs = scaleMp4SubtitleTimestamp(pts, MICROS_PER_SECOND, movieTimescale)
    return Mp4EditedSamples(editedTimestamps, editedSizes, editedDurationUs)
}

// Media3 Util.scaleMp4SubtitleTimestamp: RoundingMode.DOWN (truncate toward zero).
internal fun scaleMp4SubtitleTimestamp(value: Long, multiplier: Long, divisor: Long): Long {
    if (value == 0L || multiplier == 0L) return 0L
    return when {
        divisor >= multiplier && divisor % multiplier == 0L -> value / (divisor / multiplier)
        divisor < multiplier && multiplier % divisor == 0L -> saturatedMultiply(value, multiplier / divisor)
        divisor >= value && value != 0L && divisor % value == 0L -> multiplier / (divisor / value)
        divisor < value && value % divisor == 0L -> saturatedMultiply(multiplier, value / divisor)
        else -> scaleFallback(value, multiplier, divisor)
    }
}

private fun scaleFallback(value: Long, multiplier: Long, divisor: Long): Long {
    val numerator = saturatedMultiply(value, multiplier)
    if (numerator != Long.MAX_VALUE && numerator != Long.MIN_VALUE) return numerator / divisor
    val gcdMd = gcd(kotlin.math.abs(multiplier), kotlin.math.abs(divisor))
    val simplifiedMultiplier = multiplier / gcdMd
    var simplifiedDivisor = divisor / gcdMd
    val gcdVd = gcd(kotlin.math.abs(value), kotlin.math.abs(simplifiedDivisor))
    val simplifiedValue = value / gcdVd
    simplifiedDivisor /= gcdVd
    val simplifiedNumerator = saturatedMultiply(simplifiedValue, simplifiedMultiplier)
    if (simplifiedNumerator != Long.MAX_VALUE && simplifiedNumerator != Long.MIN_VALUE) {
        return simplifiedNumerator / simplifiedDivisor
    }
    val factor = simplifiedMultiplier.toDouble() / simplifiedDivisor
    return (simplifiedValue * factor).toLong()
}

private fun gcd(a: Long, b: Long): Long {
    var x = a
    var y = b
    while (y != 0L) {
        val t = x % y
        x = y
        y = t
    }
    return if (x == 0L) 1L else x
}

private fun saturatedMultiply(a: Long, b: Long): Long {
    if (a == 0L || b == 0L) return 0L
    val result = a * b
    if (result / b != a || (a == -1L && b == Long.MIN_VALUE) || (b == -1L && a == Long.MIN_VALUE)) {
        return if ((a < 0) == (b < 0)) Long.MAX_VALUE else Long.MIN_VALUE
    }
    return result
}

/** java.util.Arrays.binarySearch: the index of [value], or -(insertion point) - 1. */
private fun binarySearch(array: LongArray, value: Long): Int {
    var low = 0
    var high = array.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val midValue = array[mid]
        when {
            midValue < value -> low = mid + 1
            midValue > value -> high = mid - 1
            else -> return mid
        }
    }
    return -(low + 1)
}

// Media3 Util.binarySearchFloor / binarySearchCeil over a long array.
private fun binarySearchFloor(array: LongArray, value: Long, inclusive: Boolean, stayInBounds: Boolean): Int {
    var index = binarySearch(array, value)
    if (index < 0) {
        index = -(index + 2)
    } else {
        while (--index >= 0 && array[index] == value) Unit
        if (inclusive) index++
    }
    return if (stayInBounds) maxOf(0, index) else index
}

private fun binarySearchCeil(array: LongArray, value: Long, inclusive: Boolean, stayInBounds: Boolean): Int {
    var index = binarySearch(array, value)
    if (index < 0) {
        index = index.inv()
    } else {
        while (++index < array.size && array[index] == value) Unit
        if (inclusive) index--
    }
    return if (stayInBounds) minOf(array.size - 1, index) else index
}

fun mp4SubtitleEditsForParity(samples: String, configuration: String): List<Long> = try {
    fun parse(value: String): List<Long> = value.split(',').mapNotNull { token ->
        token.takeIf { field -> field.all { it in '0'..'9' || it == '+' || it == '-' } }?.toLongOrNull()
    }
    val input = parse(samples)
    val config = parse(configuration)
    require(input.size % 3 == 0 && config.size >= 4 && (config.size - 4) % 2 == 0)
    val count = input.size / 3
    val edits = if (config[3] != 0L) {
        val editCount = (config.size - 4) / 2
        Mp4EditList(LongArray(editCount) { config[4 + it * 2] }, LongArray(editCount) { config[5 + it * 2] })
    } else {
        null
    }
    val result = applyMp4SubtitleEditsKotlin(
        LongArray(count) { input[it * 3] },
        IntArray(count) { input[it * 3 + 1].toInt() },
        BooleanArray(count) { input[it * 3 + 2] != 0L },
        config[0], config[1], config[2], edits,
    )
    buildList {
        add(result.durationUs)
        for (index in result.timestamps.indices) {
            add(result.timestamps[index])
            add(result.sizes[index].toLong())
        }
    }
} catch (_: Exception) {
    listOf(Long.MIN_VALUE)
}
