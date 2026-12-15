package com.nuvio.app.features.autosync

import kotlin.math.abs

/**
 * Embedded subtitle tracks in one file are all timed to the same video, so every independent
 * track should align to the others at a near-zero constant delay. A track whose timing no other
 * independent source confirms, while at least two other sources confirm each other, is itself
 * mistimed and must not be used as a sync reference.
 *
 * Tracks that are near-identical in timing (e.g. CHS / CHT / bilingual variants from one source)
 * are grouped first, so correlated copies cannot outvote an independent track.
 */
internal object AutoSyncReferenceConsistency {
    private const val MAX_CHECKED_REFERENCES = 8
    private const val MAX_CHECKED_SOURCES = 6
    private const val MAX_AGREEING_OFFSET_MS = 1_000.0

    internal data class Reference(
        val key: String,
        val activity: AutoSyncTimelineRetimer.PreparedActivity,
        val cueCount: Int,
    )

    /** Keys of references to drop. Empty when there are fewer than three independent sources. */
    fun findOutliers(
        references: List<Reference>,
        cancellationCheck: (() -> Unit)? = null,
    ): Set<String> {
        val selected = references.take(MAX_CHECKED_REFERENCES)
        val tracks = selected.map { it.activity.fine.packed }
        val representatives = groupReferenceTracksForPlatform(tracks) ?: groupReferenceTracksKotlin(tracks)
        val sources = linkedMapOf<Int, MutableList<Reference>>()
        selected.forEachIndexed { index, reference ->
            sources.getOrPut(representatives[index]) { mutableListOf() }.add(reference)
        }
        val checked = sources.values.take(MAX_CHECKED_SOURCES)
        if (checked.size < 3) return emptySet()

        val agrees = Array(checked.size) { BooleanArray(checked.size) }
        for (first in checked.indices) {
            for (second in first + 1 until checked.size) {
                cancellationCheck?.invoke()
                val agreement = agreeAtNearZeroDelay(checked[first].first(), checked[second].first())
                agrees[first][second] = agreement
                agrees[second][first] = agreement
            }
        }

        return buildSet {
            for (candidate in checked.indices) {
                if (agrees[candidate].any { it }) continue
                val othersConfirmEachOther = checked.indices.any { first ->
                    first != candidate && checked.indices.any { second ->
                        second != candidate && second != first && agrees[first][second]
                    }
                }
                if (othersConfirmEachOther) checked[candidate].forEach { add(it.key) }
            }
        }
    }

    private fun agreeAtNearZeroDelay(reference: Reference, target: Reference): Boolean {
        val alignment = AutoSyncTimelineRetimer.findDelayOnlyAlignmentPrepared(
            referenceActivity = reference.activity,
            targetActivity = target.activity,
            targetSize = target.cueCount,
        ) ?: return false
        return abs(alignment.offsetMs) <= MAX_AGREEING_OFFSET_MS
    }

    /** Near-identical timing (e.g. CHS / CHT / bilingual variants of one source). */
    internal fun isSameSource(
        first: AutoSyncTimelineRetimer.PreparedActivity,
        second: AutoSyncTimelineRetimer.PreparedActivity,
    ): Boolean = sameReferenceSource(first.fine.packed, second.fine.packed)
}
