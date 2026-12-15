package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import kotlin.math.abs

/** Conservative constant-delay matcher for sparse embedded subtitle timelines. */
internal object AutoSyncSampledReferenceAligner {
    private const val MIN_MATCHED_CUES = 8
    private const val MIN_COVERAGE = 0.68
    private const val MIN_MARGIN = 0.08
    private const val REQUIRED_SEGMENTS = 3

    fun findDelay(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
    ): AutoSyncDelayOnlyAlignment? {
        if (reference.size < MIN_MATCHED_CUES || target.size < MIN_MATCHED_CUES) return null
        val referenceStarts = LongArray(reference.size) { reference[it].startTimeMs }.apply { sort() }
        val targetStarts = LongArray(target.size) { target[it].startTimeMs }.apply { sort() }
        val histogram = HashMap<Long, Int>()

        val counts = sampledVotesForPlatform(referenceStarts, targetStarts)
        if (counts != null && counts.size % 2 == 0) {
            // Reinsert in first-seen order so equal-count bins keep the legacy
            // HashMap traversal and tie-breaking when the candidates are sorted.
            for (index in counts.indices step 2) histogram[counts[index]] = counts[index + 1].toInt()
        } else {
            visitSampledVotesKotlin(referenceStarts, targetStarts) { bin ->
                histogram[bin] = (histogram[bin] ?: 0) + 1
            }
        }

        val candidateSeeds = mutableListOf<Long>()
        histogram.entries
            .sortedByDescending { it.value }
            .map { it.key * SAMPLED_HISTOGRAM_BIN_MS }
            .forEach { offset ->
                if (candidateSeeds.none { abs(it - offset) < SAMPLED_DISTINCT_OFFSET_MS }) {
                    candidateSeeds += offset
                }
            }
        val seeds = candidateSeeds.take(SAMPLED_MAX_CANDIDATES).toLongArray()
        val best = selectSampledCandidateForPlatform(referenceStarts, targetStarts, seeds)
            ?: selectSampledCandidateKotlin(referenceStarts, targetStarts, seeds)
            ?: return null
        if (best.matches < MIN_MATCHED_CUES || best.score < MIN_COVERAGE ||
            best.segments < REQUIRED_SEGMENTS || best.margin < MIN_MARGIN
        ) {
            return null
        }

        return AutoSyncDelayOnlyAlignment(
            offsetMs = best.offsetMs.toDouble(),
            score = best.score,
            margin = best.margin,
            segmentsPassed = best.segments,
        )
    }
}
