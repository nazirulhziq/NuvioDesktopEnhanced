package com.nuvio.app.features.autosync

private const val CUES_ID = 0x1C53BB6BL
private const val CUE_POINT_ID = 0xBBL
private const val CUE_TIME_ID = 0xB3L
private const val TRACK_POSITIONS_ID = 0xB7L
private const val TRACK_ID = 0xF7L
private const val DURATION_ID = 0xB2L

internal fun decodeMatroskaCueRowsKotlin(bytes: ByteArray, trackNumbers: IntArray): LongArray? {
    val root = readElement(bytes, 0, bytes.size) ?: return null
    if (root.id != CUES_ID) return null
    val rootEnd = root.endWithin(bytes.size) ?: return null
    val requested = trackNumbers.toSet()
    val rows = ArrayList<Long>()
    forEachChild(bytes, root.dataStart, rootEnd) point@ { point ->
        if (point.id != CUE_POINT_ID) return@point
        val pointEnd = point.endWithin(rootEnd) ?: return@point
        var ticks: Long? = null
        val positions = ArrayList<Pair<Int, Long?>>()
        forEachChild(bytes, point.dataStart, pointEnd) { child ->
            when (child.id) {
                CUE_TIME_ID -> ticks = readUnsigned(bytes, child)
                TRACK_POSITIONS_ID -> {
                    val end = child.endWithin(pointEnd)
                    if (end != null) {
                        var track: Int? = null
                        var duration: Long? = null
                        forEachChild(bytes, child.dataStart, end) { field ->
                            when (field.id) {
                                TRACK_ID -> track = readUnsigned(bytes, field)?.toInt()
                                DURATION_ID -> duration = readUnsigned(bytes, field)
                            }
                        }
                        track?.takeIf { it in requested }?.let { positions.add(it to duration) }
                    }
                }
            }
        }
        val time = ticks ?: return@point
        positions.forEach { (track, duration) ->
            rows.add(track.toLong())
            rows.add(time)
            rows.add(duration ?: -1L)
        }
    }
    return rows.toLongArray()
}

@OptIn(ExperimentalStdlibApi::class)
fun matroskaCueRowsForParity(raw: String, tracks: String): List<Long> {
    val bytes = runCatching { raw.hexToByteArray() }.getOrNull() ?: return listOf(Long.MIN_VALUE)
    val selected = tracks.split(',').mapNotNull { field ->
        field.takeIf { token -> token.all { it in '0'..'9' || it == '+' || it == '-' } }?.toIntOrNull()
    }.toIntArray()
    return decodeMatroskaCueRowsKotlin(bytes, selected)?.toList() ?: listOf(Long.MIN_VALUE)
}

internal fun forEachChild(
    bytes: ByteArray,
    start: Int,
    endExclusive: Int,
    action: (EbmlElement) -> Unit,
) {
    var position = start
    var count = 0
    while (position < endExclusive && count++ < 1_000_000) {
        val child = readElement(bytes, position, endExclusive) ?: break
        val end = child.endWithin(endExclusive) ?: break
        action(child)
        if (end <= position) break
        position = end
    }
}

internal fun readElement(bytes: ByteArray, offset: Int, limit: Int): EbmlElement? {
    if (offset < 0 || offset >= limit || limit > bytes.size) return null
    val idLength = vintLength(bytes[offset].toInt() and 0xFF) ?: return null
    if (idLength > 4 || offset + idLength >= limit) return null

    var id = 0L
    for (index in 0 until idLength) {
        id = (id shl 8) or (bytes[offset + index].toLong() and 0xFFL)
    }

    val sizeOffset = offset + idLength
    val sizeLength = vintLength(bytes[sizeOffset].toInt() and 0xFF) ?: return null
    if (sizeLength > 8 || sizeOffset + sizeLength > limit) return null
    val markerMask = 1 shl (8 - sizeLength)
    var sizeValue = (bytes[sizeOffset].toInt() and (markerMask - 1)).toLong()
    for (index in 1 until sizeLength) {
        sizeValue = (sizeValue shl 8) or (bytes[sizeOffset + index].toLong() and 0xFFL)
    }
    val unknownValue = (1L shl (7 * sizeLength)) - 1L
    val size = if (sizeValue == unknownValue) null else sizeValue
    val dataStart = sizeOffset + sizeLength
    return EbmlElement(
        id = id,
        size = size,
        headerStart = offset,
        dataStart = dataStart,
        headerSize = dataStart - offset,
    )
}

private fun vintLength(firstByte: Int): Int? {
    if (firstByte == 0) return null
    var mask = 0x80
    var length = 1
    while ((firstByte and mask) == 0) {
        mask = mask ushr 1
        length++
        if (length > 8) return null
    }
    return length
}

internal fun readUnsigned(bytes: ByteArray, element: EbmlElement): Long? {
    val size = element.size ?: return null
    if (size !in 1L..8L) return null
    val end = element.dataStart + size.toInt()
    if (end > bytes.size) return null
    var value = 0L
    for (index in element.dataStart until end) {
        value = (value shl 8) or (bytes[index].toLong() and 0xFFL)
    }
    return value
}

internal data class EbmlElement(
    val id: Long,
    val size: Long?,
    val headerStart: Int,
    val dataStart: Int,
    val headerSize: Int,
) {
    fun endWithin(limit: Int): Int? {
        val contentSize = size ?: return null
        if (contentSize < 0L || contentSize > Int.MAX_VALUE) return null
        val end = dataStart.toLong() + contentSize
        if (end > limit.toLong()) return null
        return end.toInt()
    }
}
