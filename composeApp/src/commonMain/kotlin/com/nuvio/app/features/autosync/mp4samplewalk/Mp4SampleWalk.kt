package com.nuvio.app.features.autosync

private const val FULL_HEADER_SIZE = 12
private const val INDEX_UNSET = -1

internal data class Mp4SampleWalk(
    val timestamps: LongArray,
    val sizes: IntArray,
    val keyFrames: BooleanArray,
    val duration: Long,
    val hasDeclaredSamples: Boolean,
)

// Each pair describes the start and exclusive end of stsz, stz2, stco, co64, stsc, stts, stss, ctts.
internal fun readMp4SamplesKotlin(bytes: ByteArray, bounds: IntArray): Mp4SampleWalk {
    fun box(index: Int): Mp4SampleReader? {
        val start = bounds[index * 2]
        val end = bounds[index * 2 + 1]
        if (start == -1 && end == -1) return null
        check(start in 0..bytes.size && end in start..bytes.size)
        return Mp4SampleReader(bytes, start, end)
    }
    require(bounds.size == 16)
    val sampleSizes = box(0)?.let(::StszSizes)
        ?: box(1)?.let(::Stz2Sizes)
        ?: throw Mp4ParseException("Track has no sample table size information")
    var sampleCount = sampleSizes.sampleCount
    if (sampleCount == 0) return Mp4SampleWalk(LongArray(0), IntArray(0), BooleanArray(0), 0, false)

    val offsets32 = box(2)
    val chunkOffsetsAreLongs = offsets32 == null
    val chunkOffsets = offsets32 ?: box(3) ?: throw Mp4ParseException("no stco")
    val stsc = box(4) ?: throw Mp4ParseException("no stsc")
    val stts = box(5) ?: throw Mp4ParseException("no stts")
    var stss = box(6)
    val ctts = box(7)


    val chunkIterator = ChunkIterator(stsc, chunkOffsets, chunkOffsetsAreLongs)

    stts.position = FULL_HEADER_SIZE
    var remainingTimestampDeltaChanges = stts.readUnsignedIntToInt() - 1
    var remainingSamplesAtTimestampDelta = stts.readUnsignedIntToInt()
    var timestampDeltaInTimeUnits = stts.readUnsignedIntToInt()

    var remainingSamplesAtTimestampOffset = 0
    var remainingTimestampOffsetChanges = 0
    var timestampOffset = 0
    if (ctts != null) {
        ctts.position = FULL_HEADER_SIZE
        remainingTimestampOffsetChanges = ctts.readUnsignedIntToInt()
    }

    var nextSynchronizationSampleIndex = INDEX_UNSET
    var remainingSynchronizationSamples = 0
    if (stss != null) {
        stss.position = FULL_HEADER_SIZE
        remainingSynchronizationSamples = stss.readUnsignedIntToInt()
        if (remainingSynchronizationSamples > 0) {
            nextSynchronizationSampleIndex = stss.readUnsignedIntToInt() - 1
        } else {
            // An empty stss makes every sample a sync sample.
            stss = null
        }
    }

    var sizes = IntArray(sampleCount)
    var timestamps = LongArray(sampleCount)
    var keyFrames = BooleanArray(sampleCount)
    var timestampTimeUnits = 0L
    var remainingSamplesInChunk = 0

    for (i in 0 until sampleCount) {
        var chunkDataComplete = true
        while (remainingSamplesInChunk == 0) {
            chunkDataComplete = chunkIterator.moveNext()
            if (!chunkDataComplete) break
            remainingSamplesInChunk = chunkIterator.numSamples
        }
        if (!chunkDataComplete) {
            // Unexpected end of chunk data: keep the samples read so far.
            sampleCount = i
            sizes = sizes.copyOf(sampleCount)
            timestamps = timestamps.copyOf(sampleCount)
            keyFrames = keyFrames.copyOf(sampleCount)
            break
        }

        if (ctts != null) {
            while (remainingSamplesAtTimestampOffset == 0 && remainingTimestampOffsetChanges > 0) {
                remainingSamplesAtTimestampOffset = ctts.readUnsignedIntToInt()
                // Read as signed, like Media3: some streams store negative offsets in version 0.
                timestampOffset = ctts.readInt()
                remainingTimestampOffsetChanges--
            }
            remainingSamplesAtTimestampOffset--
        }

        sizes[i] = sampleSizes.readNextSampleSize()
        timestamps[i] = timestampTimeUnits + timestampOffset

        keyFrames[i] = stss == null
        if (i == nextSynchronizationSampleIndex) {
            keyFrames[i] = true
            remainingSynchronizationSamples--
            if (remainingSynchronizationSamples > 0) {
                nextSynchronizationSampleIndex = stss!!.readUnsignedIntToInt() - 1
            }
        }

        timestampTimeUnits += timestampDeltaInTimeUnits
        remainingSamplesAtTimestampDelta--
        if (remainingSamplesAtTimestampDelta == 0 && remainingTimestampDeltaChanges > 0) {
            remainingSamplesAtTimestampDelta = stts.readUnsignedIntToInt()
            // Read as signed, like Media3: some streams store negative deltas.
            timestampDeltaInTimeUnits = stts.readInt()
            remainingTimestampDeltaChanges--
        }
        remainingSamplesInChunk--
    }

    return Mp4SampleWalk(timestamps, sizes, keyFrames, timestampTimeUnits + timestampOffset, true)
}

@OptIn(ExperimentalStdlibApi::class)
fun mp4SampleWalkForParity(hex: String, ranges: String): List<Long> = try {
    val bounds = ranges.split(',').mapNotNull { token ->
        token.takeIf { field -> field.all { it in '0'..'9' || it == '-' || it == '+' } }?.toIntOrNull()
    }.toIntArray()
    val result = readMp4SamplesKotlin(hex.hexToByteArray(), bounds)
    buildList {
        add(result.duration)
        add(if (result.hasDeclaredSamples) 1L else 0L)
        for (index in result.timestamps.indices) {
            add(result.timestamps[index])
            add(result.sizes[index].toLong())
            add(if (result.keyFrames[index]) 1L else 0L)
        }
    }
} catch (_: Exception) {
    listOf(Long.MIN_VALUE)
}


internal class Mp4ParseException(message: String) : Exception(message)

private interface SampleSizes {
    val sampleCount: Int
    fun readNextSampleSize(): Int
}

private class StszSizes(private val data: Mp4SampleReader) : SampleSizes {
    private val fixedSampleSize: Int
    override val sampleCount: Int

    init {
        data.position = FULL_HEADER_SIZE
        fixedSampleSize = data.readUnsignedIntToInt()
        sampleCount = data.readUnsignedIntToInt()
    }

    override fun readNextSampleSize(): Int =
        if (fixedSampleSize == 0) data.readUnsignedIntToInt() else fixedSampleSize
}

private class Stz2Sizes(private val data: Mp4SampleReader) : SampleSizes {
    private val fieldSize: Int
    override val sampleCount: Int
    private var sampleIndex = 0
    private var currentByte = 0

    init {
        data.position = FULL_HEADER_SIZE
        fieldSize = data.readUnsignedIntToInt() and 0xFF
        sampleCount = data.readUnsignedIntToInt()
    }

    override fun readNextSampleSize(): Int = when (fieldSize) {
        8 -> data.readUnsignedByte()
        16 -> data.readUnsignedShort()
        else -> if (sampleIndex++ % 2 == 0) {
            currentByte = data.readUnsignedByte()
            (currentByte and 0xF0) shr 4
        } else {
            currentByte and 0x0F
        }
    }
}

private class ChunkIterator(
    private val stsc: Mp4SampleReader,
    private val chunkOffsets: Mp4SampleReader,
    private val chunkOffsetsAreLongs: Boolean,
) {
    val length: Int
    var index: Int = -1
    var numSamples: Int = 0
    private var nextSamplesPerChunkChangeIndex: Int
    private var remainingSamplesPerChunkChanges: Int

    init {
        chunkOffsets.position = FULL_HEADER_SIZE
        length = chunkOffsets.readUnsignedIntToInt()
        stsc.position = FULL_HEADER_SIZE
        remainingSamplesPerChunkChanges = stsc.readUnsignedIntToInt()
        if (stsc.readInt() != 1) throw Mp4ParseException("first_chunk must be 1")
        nextSamplesPerChunkChangeIndex = 0
    }

    fun moveNext(): Boolean {
        if (++index == length) return false
        if (chunkOffsetsAreLongs) chunkOffsets.readUnsignedLongToLong() else chunkOffsets.readUnsignedInt()
        if (index == nextSamplesPerChunkChangeIndex) {
            numSamples = stsc.readUnsignedIntToInt()
            stsc.skip(4) // sample_description_index
            nextSamplesPerChunkChangeIndex =
                if (--remainingSamplesPerChunkChanges > 0) stsc.readUnsignedIntToInt() - 1 else INDEX_UNSET
        }
        return true
    }
}

/** Big-endian Mp4SampleReader over one box; [position] is relative to the box start, like Media3's leaf data. */
internal class Mp4SampleReader(private val bytes: ByteArray, private val start: Int, private val end: Int) {
    var position: Int = 0

    private fun take(count: Int): Int {
        val at = start + position
        if (count < 0 || at < start || at + count > end) throw IndexOutOfBoundsException("box overrun")
        position += count
        return at
    }

    fun skip(count: Int) {
        take(count)
    }

    fun readUnsignedByte(): Int = bytes[take(1)].toInt() and 0xFF

    fun readUnsignedShort(): Int {
        val at = take(2)
        return ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
    }

    fun readShort(): Int = readUnsignedShort().toShort().toInt()

    fun readInt(): Int {
        val at = take(4)
        return ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)
    }

    fun readUnsignedInt(): Long = readInt().toLong() and 0xFFFFFFFFL

    fun readUnsignedIntToInt(): Int {
        val value = readInt()
        check(value >= 0) { "Top bit not zero: $value" }
        return value
    }

    fun readLong(): Long = (readUnsignedInt() shl 32) or readUnsignedInt()

    fun readUnsignedLongToLong(): Long {
        val value = readLong()
        check(value >= 0) { "Top bit not zero: $value" }
        return value
    }
}
