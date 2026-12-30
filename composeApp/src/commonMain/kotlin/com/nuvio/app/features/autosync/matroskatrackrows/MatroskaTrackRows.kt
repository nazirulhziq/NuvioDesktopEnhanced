package com.nuvio.app.features.autosync

private const val ID_TRACKS = 0x1654AE6BL
private const val ID_TRACK_ENTRY = 0xAEL
private const val ID_TRACK_NUMBER = 0xD7L
private const val ID_TRACK_TYPE = 0x83L
private const val ID_FLAG_DEFAULT = 0x88L
private const val ID_FLAG_FORCED = 0x55AAL
private const val ID_FLAG_HEARING_IMPAIRED = 0x55ABL
private const val ID_FLAG_VISUAL_IMPAIRED = 0x55ACL
private const val ID_FLAG_TEXT_DESCRIPTIONS = 0x55ADL
private const val ID_FLAG_COMMENTARY = 0x55AFL
private const val ID_NAME = 0x536EL
private const val ID_LANGUAGE = 0x22B59CL
private const val ID_LANGUAGE_IETF = 0x22B59DL
private const val ID_CODEC_ID = 0x86L
private const val TRACK_TYPE_SUBTITLE = 17L

internal const val MATROSKA_SUBTITLE_TRACK_ROW_WIDTH = 10

internal fun readMatroskaTrackRowsKotlin(tracksElement: ByteArray): IntArray {
    val root = readElement(tracksElement, 0, tracksElement.size) ?: return IntArray(0)
    if (root.id != ID_TRACKS) return IntArray(0)
    val rootEnd = root.endWithin(tracksElement.size) ?: return IntArray(0)
    val result = mutableListOf<Int>()

    forEachChild(tracksElement, root.dataStart, rootEnd) { entry ->
        if (entry.id != ID_TRACK_ENTRY) return@forEachChild
        val entryEnd = entry.endWithin(rootEnd) ?: return@forEachChild

        var number: Int? = null
        var type: Long? = null
        var name: EbmlElement? = null
        var language: EbmlElement? = null
        var languageIetf: EbmlElement? = null
        var codecId: EbmlElement? = null
        var isDefault = true
        var forced = false
        var hearingImpaired = false
        var visualImpaired = false
        var textDescriptions = false
        var commentary = false

        forEachChild(tracksElement, entry.dataStart, entryEnd) { child ->
            when (child.id) {
                ID_TRACK_NUMBER -> number = readUnsigned(tracksElement, child)?.toInt()
                ID_TRACK_TYPE -> type = readUnsigned(tracksElement, child)
                ID_NAME -> name = child
                ID_LANGUAGE -> language = child
                ID_LANGUAGE_IETF -> languageIetf = child
                ID_CODEC_ID -> codecId = child
                ID_FLAG_DEFAULT -> isDefault = readUnsigned(tracksElement, child) != 0L
                ID_FLAG_FORCED -> forced = readUnsigned(tracksElement, child) == 1L
                ID_FLAG_HEARING_IMPAIRED -> hearingImpaired = readUnsigned(tracksElement, child) == 1L
                ID_FLAG_VISUAL_IMPAIRED -> visualImpaired = readUnsigned(tracksElement, child) == 1L
                ID_FLAG_TEXT_DESCRIPTIONS -> textDescriptions = readUnsigned(tracksElement, child) == 1L
                ID_FLAG_COMMENTARY -> commentary = readUnsigned(tracksElement, child) == 1L
            }
        }
        val trackNumber = number
        if (trackNumber != null && type == TRACK_TYPE_SUBTITLE) {
            result += trackNumber
            var flags = 0
            if (isDefault) flags = flags or 1
            if (forced) flags = flags or 2
            if (hearingImpaired) flags = flags or 4
            if (visualImpaired) flags = flags or 8
            if (textDescriptions) flags = flags or 16
            if (commentary) flags = flags or 32
            result += flags
            for (field in arrayOf(name, language, languageIetf, codecId)) {
                result += field?.dataStart ?: -1
                result += field?.size?.toInt() ?: 0
            }
        }
    }
    return result.toIntArray()
}

@OptIn(ExperimentalStdlibApi::class)
fun matroskaTrackRowsForParity(raw: String, ignored: String): List<Int> {
    if (ignored.isNotEmpty()) return emptyList()
    val bytes = runCatching { raw.hexToByteArray() }.getOrNull() ?: return emptyList()
    return readMatroskaTrackRowsKotlin(bytes).toList()
}
