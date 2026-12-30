package com.nuvio.app.features.autosync

private const val ID_SEEK_HEAD = 0x114D9B74L
private const val ID_INFO = 0x1549A966L
private const val ID_SEEK = 0x4DBBL
private const val ID_SEEK_ID = 0x53ABL
private const val ID_SEEK_POSITION = 0x53ACL
private const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
private const val DEFAULT_TIMESTAMP_SCALE_NS = 1_000_000L

internal fun parseMatroskaSeekHeadKotlin(seekHeadElement: ByteArray): Map<Long, Long> {
    val root = readElement(seekHeadElement, 0, seekHeadElement.size) ?: return emptyMap()
    if (root.id != ID_SEEK_HEAD) return emptyMap()
    val rootEnd = root.endWithin(seekHeadElement.size) ?: return emptyMap()
    val result = mutableMapOf<Long, Long>()

    forEachChild(seekHeadElement, root.dataStart, rootEnd) { seek ->
        if (seek.id != ID_SEEK) return@forEachChild
        val seekEnd = seek.endWithin(rootEnd) ?: return@forEachChild
        var targetId: Long? = null
        var position: Long? = null
        forEachChild(seekHeadElement, seek.dataStart, seekEnd) { child ->
            when (child.id) {
                ID_SEEK_ID -> targetId = readBinaryId(seekHeadElement, child)
                ID_SEEK_POSITION -> position = readUnsigned(seekHeadElement, child)
            }
        }
        val id = targetId
        val relativePosition = position
        if (id != null && relativePosition != null) {
            if (id !in result) result[id] = relativePosition
        }
    }
    return result
}

internal fun parseMatroskaTimestampScaleKotlin(infoElement: ByteArray): Long {
    val root = readElement(infoElement, 0, infoElement.size) ?: return DEFAULT_TIMESTAMP_SCALE_NS
    if (root.id != ID_INFO) return DEFAULT_TIMESTAMP_SCALE_NS
    val rootEnd = root.endWithin(infoElement.size) ?: return DEFAULT_TIMESTAMP_SCALE_NS
    var scale = DEFAULT_TIMESTAMP_SCALE_NS
    forEachChild(infoElement, root.dataStart, rootEnd) { child ->
        if (child.id == ID_TIMESTAMP_SCALE) {
            readUnsigned(infoElement, child)?.takeIf { it > 0L }?.let { scale = it }
        }
    }
    return scale
}

private fun readBinaryId(bytes: ByteArray, element: EbmlElement): Long? {
    val size = element.size ?: return null
    if (size !in 1L..4L) return null
    val end = element.dataStart + size.toInt()
    if (end > bytes.size) return null
    var value = 0L
    for (index in element.dataStart until end) {
        value = (value shl 8) or (bytes[index].toLong() and 0xFFL)
    }
    return value
}


@OptIn(ExperimentalStdlibApi::class)
fun matroskaHeaderIndexForParity(raw: String, mode: String): List<Long> {
    val bytes = runCatching { raw.hexToByteArray() }.getOrNull() ?: return emptyList()
    return when (mode) {
        "seek" -> parseMatroskaSeekHeadKotlin(bytes).entries.flatMap { (id, offset) -> listOf(id, offset) }
        "scale" -> listOf(parseMatroskaTimestampScaleKotlin(bytes))
        else -> emptyList()
    }
}
