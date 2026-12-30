package com.nuvio.app.features.autosync

internal fun findMatroskaMarkerOffsetsKotlin(bytes: ByteArray, marker: ByteArray): IntArray {
    if (marker.isEmpty() || bytes.size < marker.size) return IntArray(0)
    val matches = ArrayList<Int>()
    outer@ for (position in 0..bytes.size - marker.size) {
        for (offset in marker.indices) {
            if (bytes[position + offset] != marker[offset]) continue@outer
        }
        matches.add(position)
    }
    return matches.toIntArray()
}

private fun decodeMarkerHex(encoded: String): ByteArray? {
    if (encoded.length % 2 != 0) return null
    return ByteArray(encoded.length / 2) { index ->
        val first = encoded[index * 2]
        val second = encoded[index * 2 + 1]
        if (first.code > 127 || second.code > 127) return null
        val high = first.digitToIntOrNull(16) ?: return null
        val low = second.digitToIntOrNull(16) ?: return null
        ((high shl 4) or low).toByte()
    }
}

fun matroskaMarkerOffsetsForParity(encodedBytes: String, encodedMarker: String): List<Int> {
    val bytes = decodeMarkerHex(encodedBytes) ?: return emptyList()
    val marker = decodeMarkerHex(encodedMarker) ?: return emptyList()
    return findMatroskaMarkerOffsetsKotlin(bytes, marker).toList()
}
