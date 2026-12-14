package com.nuvio.app.features.autosync

import kotlin.math.abs

internal data class AutoSyncCueGroup(
    val referenceStartIndex: Int,
    val referenceCount: Int,
    val targetStartIndex: Int,
    val targetCount: Int,
    val cost: Double,
)

internal data class CueMatchSummary(
    val matchedTarget: Int,
    val matchedReference: Int,
    val longestTargetSkip: Int,
    val averageCost: Double,
    val medianResidualMs: Double,
    val oneToOne: Int,
    val oneToTwo: Int,
    val twoToOne: Int,
    val oneToThree: Int,
    val threeToOne: Int,
    val twoToTwo: Int,
)

internal fun summarizeCueMatchesKotlin(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    groups: List<AutoSyncCueGroup>,
): CueMatchSummary {
    val matchedTarget = BooleanArray(targetStarts.size)
    val matchedReference = BooleanArray(referenceStarts.size)
    val residuals = DoubleArray(groups.size)
    for ((index, group) in groups.withIndex()) {
        for (cue in group.targetStartIndex until group.targetStartIndex + group.targetCount) matchedTarget[cue] = true
        for (cue in group.referenceStartIndex until group.referenceStartIndex + group.referenceCount) matchedReference[cue] = true
        residuals[index] = abs(referenceStarts[group.referenceStartIndex] - targetStarts[group.targetStartIndex])
    }
    residuals.sort()

    var longestTargetSkip = 0
    var currentSkip = 0
    for (matched in matchedTarget) {
        currentSkip = if (matched) 0 else currentSkip + 1
        longestTargetSkip = maxOf(longestTargetSkip, currentSkip)
    }
    val shapeCounts = groups.groupingBy { "${it.referenceCount}:${it.targetCount}" }.eachCount()
    return CueMatchSummary(
        matchedTarget = matchedTarget.count { it },
        matchedReference = matchedReference.count { it },
        longestTargetSkip = longestTargetSkip,
        averageCost = groups.map { it.cost }.average(),
        medianResidualMs = residuals[residuals.size / 2],
        oneToOne = shapeCounts["1:1"] ?: 0,
        oneToTwo = shapeCounts["1:2"] ?: 0,
        twoToOne = shapeCounts["2:1"] ?: 0,
        oneToThree = shapeCounts["1:3"] ?: 0,
        threeToOne = shapeCounts["3:1"] ?: 0,
        twoToTwo = shapeCounts["2:2"] ?: 0,
    )
}

fun cueMatchSummaryForParity(reference: String, target: String, rawGroups: String): List<Double> {
    val referenceStarts = reference.split(',').mapNotNull { it.toLongOrNull()?.toDouble() }.toDoubleArray()
    val targetStarts = target.split(',').mapNotNull { it.toLongOrNull()?.toDouble() }.toDoubleArray()
    val groups = ArrayList<AutoSyncCueGroup>()
    var referenceEnd = 0
    var targetEnd = 0
    for (raw in rawGroups.split(';')) {
        val fields = raw.split(',').mapNotNull { it.toIntOrNull() }
        if (fields.size != 5) return emptyList()
        val (r, nr, t, nt, cost) = fields
        if (nr !in 1..3 || nt !in 1..3 || nr + nt > 4 ||
            r < referenceEnd || t < targetEnd || r > referenceStarts.size - nr || t > targetStarts.size - nt
        ) return emptyList()
        groups += AutoSyncCueGroup(r, nr, t, nt, cost / 10.0)
        referenceEnd = r + nr
        targetEnd = t + nt
    }
    val summary = summarizeCueMatchesKotlin(referenceStarts, targetStarts, groups)
    return with(summary) {
        listOf(matchedTarget.toDouble(), matchedReference.toDouble(), longestTargetSkip.toDouble(),
            averageCost, medianResidualMs, oneToOne.toDouble(), oneToTwo.toDouble(), twoToOne.toDouble(),
            oneToThree.toDouble(), threeToOne.toDouble(), twoToTwo.toDouble())
    }
}
