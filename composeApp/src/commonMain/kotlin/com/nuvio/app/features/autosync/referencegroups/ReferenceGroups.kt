package com.nuvio.app.features.autosync

internal fun sameReferenceSource(first: LongArray, second: LongArray): Boolean {
    var intersection = 0
    var union = 0
    for (word in 0 until maxOf(first.size, second.size)) {
        val a = first.getOrElse(word) { 0L }
        val b = second.getOrElse(word) { 0L }
        intersection += (a and b).countOneBits()
        union += (a or b).countOneBits()
    }
    return union != 0 && intersection.toDouble() / union.toDouble() >= 0.90
}

internal fun groupReferenceTracksKotlin(tracks: List<LongArray>): IntArray {
    val representatives = ArrayList<Int>()
    return IntArray(tracks.size) { index ->
        representatives.firstOrNull { sameReferenceSource(tracks[it], tracks[index]) }
            ?: index.also { representatives.add(it) }
    }
}

fun referenceGroupsForParity(raw: String): List<Int> {
    val tracks = raw.split(';').take(8).map { track ->
        track.split(',').mapNotNull { it.toLongOrNull() }.toLongArray()
    }
    return groupReferenceTracksKotlin(tracks).toList()
}
