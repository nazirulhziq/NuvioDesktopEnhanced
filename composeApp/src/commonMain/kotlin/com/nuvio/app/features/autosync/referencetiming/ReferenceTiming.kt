package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

private data class Fingerprint(val count: Int, val first: Long, val last: Long, val hash: Long)

internal fun <T> groupReferenceTimingsKotlin(tracks: List<T>, cues: (T) -> List<SubtitleSyncCue>): List<List<T>> {
    val buckets = linkedMapOf<Fingerprint, MutableList<MutableList<T>>>()
    for (track in tracks) {
        val timeline = cues(track)
        var hash = 1_125_899_906_842_597L
        for (cue in timeline) {
            hash = hash * 31 + cue.startTimeMs
            hash = hash * 31 + cue.endTimeMs
        }
        val key = Fingerprint(timeline.size, timeline.firstOrNull()?.startTimeMs ?: -1L, timeline.lastOrNull()?.startTimeMs ?: -1L, hash)
        val bucket = buckets.getOrPut(key) { mutableListOf() }
        val group = bucket.firstOrNull {
            val representative = cues(it.first())
            representative.size == timeline.size && representative.indices.all { index ->
                representative[index].startTimeMs == timeline[index].startTimeMs &&
                    representative[index].endTimeMs == timeline[index].endTimeMs
            }
        }
        if (group == null) bucket.add(mutableListOf(track)) else group.add(track)
    }
    return buckets.values.flatten()
}

fun referenceTimingForParity(raw: String, mode: String): List<Long> {
    if (mode != "group" || raw.isEmpty()) return emptyList()
    val tracks = raw.split(';').map { row ->
        val values = row.split(',').mapNotNull(String::toLongOrNull)
        if (values.size % 2 != 0) return emptyList()
        values.chunked(2).map { (start, end) -> SubtitleSyncCue(start, end, "") }
    }
    val groups = groupReferenceTimingsKotlin(tracks.indices.toList()) { tracks[it] }
    return buildList {
        for (group in groups) {
            add(group.size.toLong())
            for (index in group) add(index.toLong())
        }
    }
}
