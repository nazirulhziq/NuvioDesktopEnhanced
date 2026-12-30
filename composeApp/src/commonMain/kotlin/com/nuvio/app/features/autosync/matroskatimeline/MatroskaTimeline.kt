package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

private const val LAST_MKV_CUE_ESTIMATED_DURATION_MS = 2_000L
private const val MAX_MKV_INTER_CUE_ESTIMATED_DURATION_MS = 4_000L
private const val MIN_INDEXED_CUES = 8

internal data class MatroskaCueTrack(val number: Int, val isPgs: Boolean, val forced: Boolean, val commentary: Boolean)
internal data class IndexedSubtitleTimeline(val cues: List<SubtitleSyncCue>, val estimatedEndStartsMs: Set<Long>)
private data class PendingIndexedCue(val startTimeMs: Long, val explicitDurationMs: Long?)

internal fun assembleMatroskaTimelineKotlin(
    rows: LongArray,
    subtitleTracks: List<MatroskaCueTrack>,
    timestampScaleNs: Long,
): Map<Int, IndexedSubtitleTimeline> {
    val trackNumbers = subtitleTracks.map { it.number }.distinct()
    val pendingByTrack = trackNumbers.associateWith { mutableListOf<PendingIndexedCue>() }
    for (index in rows.indices step 3) {
        val startMs = ticksToMs(rows[index + 1], timestampScaleNs) ?: continue
        val durationMs = ticksToMs(rows[index + 2], timestampScaleNs)?.takeIf { it > 0L }
        pendingByTrack[rows[index].toInt()]?.add(PendingIndexedCue(startMs, durationMs))
    }

    val tracksByNumber = subtitleTracks.associateBy { it.number }
    val peerDialogueCueCounts = subtitleTracks
        .asSequence()
        .filter { track ->
            !track.isPgs &&
                !track.forced &&
                !track.commentary
        }
        .mapNotNull { track ->
            pendingByTrack[track.number]
                ?.size
                ?.takeIf { it >= MIN_INDEXED_CUES }
        }
        .sorted()
        .toList()
    val peerDialogueCueCount = peerDialogueCueCounts
        .takeIf { it.isNotEmpty() }
        ?.let { counts -> counts[counts.size / 2] }

    return pendingByTrack.mapValues { (trackNumber, pending) ->
        val sorted = pending
            .sortedBy { it.startTimeMs }
            .distinctBy { it.startTimeMs }

        if (tracksByNumber[trackNumber]?.isPgs == true) {
            buildPgsIndexedTimeline(
                sorted = sorted,
                peerDialogueCueCount = peerDialogueCueCount,
            )
        } else {
            buildDefaultIndexedTimeline(sorted)
        }
    }
}


/**
 * PGS commonly indexes both a visible display and the later clear display set. AutoSync only
 * needs the resulting visibility interval, not the bitmap. Pair those events only when that
 * interpretation is supported by peer text-track density (when available); otherwise preserve
 * the original cue timeline. This keeps the fast O(n), zero-extra-I/O path conservative.
 */
private fun buildPgsIndexedTimeline(
    sorted: List<PendingIndexedCue>,
    peerDialogueCueCount: Int?,
): IndexedSubtitleTimeline {
    if (sorted.size < 2) {
        return IndexedSubtitleTimeline(
            cues = emptyList(),
            estimatedEndStartsMs = emptySet(),
        )
    }

    val pairedCount = sorted.size / 2
    val explicitDurationCount = sorted.count { (it.explicitDurationMs ?: 0L) > 0L }
    val shouldPair = if (peerDialogueCueCount != null) {
        val rawDelta = if (sorted.size >= peerDialogueCueCount) {
            sorted.size - peerDialogueCueCount
        } else {
            peerDialogueCueCount - sorted.size
        }
        val pairedDelta = if (pairedCount >= peerDialogueCueCount) {
            pairedCount - peerDialogueCueCount
        } else {
            peerDialogueCueCount - pairedCount
        }

        // Require a material improvement, not a marginal count coincidence.
        pairedDelta.toLong() * 3L <= rawDelta.toLong() * 2L
    } else {
        // With no peer text track, explicit durations on most entries are evidence that the
        // index already represents visible cues rather than alternating display/clear events.
        explicitDurationCount.toLong() * 4L < sorted.size.toLong() * 3L
    }

    if (!shouldPair) {
        return buildDefaultIndexedTimeline(sorted)
    }

    val cues = ArrayList<SubtitleSyncCue>(pairedCount)
    var index = 0
    while (index + 1 < sorted.size) {
        val display = sorted[index]
        val clear = sorted[index + 1]
        if (clear.startTimeMs > display.startTimeMs) {
            val explicitEndMs = display.explicitDurationMs
                ?.takeIf { duration ->
                    duration > 0L && display.startTimeMs <= Long.MAX_VALUE - duration
                }
                ?.let { duration -> display.startTimeMs + duration }
            val endTimeMs = explicitEndMs
                ?.coerceAtMost(clear.startTimeMs)
                ?: clear.startTimeMs

            if (endTimeMs > display.startTimeMs) {
                cues += SubtitleSyncCue(
                    startTimeMs = display.startTimeMs,
                    endTimeMs = endTimeMs,
                    text = "",
                )
            }
        }
        index += 2
    }

    return IndexedSubtitleTimeline(
        cues = cues,
        estimatedEndStartsMs = emptySet(),
    )
}

private fun buildDefaultIndexedTimeline(
    sorted: List<PendingIndexedCue>,
): IndexedSubtitleTimeline {
    val estimatedEndStartsMs = HashSet<Long>()

    val cues = sorted.mapIndexed { index, cue ->
        val durationMs = cue.explicitDurationMs ?: run {
            estimatedEndStartsMs += cue.startTimeMs
            val nextStartMs = sorted.getOrNull(index + 1)?.startTimeMs
            if (nextStartMs != null && nextStartMs > cue.startTimeMs) {
                (nextStartMs - cue.startTimeMs)
                    .coerceAtMost(MAX_MKV_INTER_CUE_ESTIMATED_DURATION_MS)
                    .coerceAtLeast(1L)
            } else {
                LAST_MKV_CUE_ESTIMATED_DURATION_MS
            }
        }
        SubtitleSyncCue(
            startTimeMs = cue.startTimeMs,
            endTimeMs = cue.startTimeMs + durationMs,
            text = "",
        )
    }

    return IndexedSubtitleTimeline(
        cues = cues,
        estimatedEndStartsMs = estimatedEndStartsMs,
    )
}

private fun ticksToMs(ticks: Long, timestampScaleNs: Long): Long? {
    if (ticks < 0L || timestampScaleNs <= 0L) return null
    if (ticks > Long.MAX_VALUE / timestampScaleNs) {
        return ((ticks.toDouble() * timestampScaleNs.toDouble()) / 1_000_000.0)
            .takeIf { it.isFinite() && it >= 0.0 && it <= Long.MAX_VALUE.toDouble() }
            ?.toLong()
    }
    return ticks * timestampScaleNs / 1_000_000L
}


fun matroskaTimelineForParity(rows: String, config: String): List<Long> {
    fun readLongs(text: String): List<Long> = text.split(',').mapNotNull { it.toLongOrNull() }
    val input = readLongs(rows)
    val settings = readLongs(config)
    if (input.size % 3 != 0 || settings.isEmpty() || (settings.size - 1) % 2 != 0) return emptyList()
    val tracks = (1 until settings.size step 2).map { index ->
        val flags = settings[index + 1].toInt()
        MatroskaCueTrack(settings[index].toInt(), flags and 1 != 0, flags and 2 != 0, flags and 4 != 0)
    }
    return buildList {
        for ((track, timeline) in assembleMatroskaTimelineKotlin(input.toLongArray(), tracks, settings[0])) {
            add(track.toLong())
            add(timeline.cues.size.toLong())
            for (cue in timeline.cues) {
                add(cue.startTimeMs)
                add(cue.endTimeMs)
                add(if (cue.startTimeMs in timeline.estimatedEndStartsMs) 1L else 0L)
            }
        }
    }
}
