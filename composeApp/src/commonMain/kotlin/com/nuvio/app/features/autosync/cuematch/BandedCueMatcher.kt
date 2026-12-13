package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal class CueMatchInput(
    val referenceStarts: DoubleArray,
    val referenceEnds: DoubleArray,
    val estimatedEndPrefix: IntArray,
    val transformedTargetStarts: DoubleArray,
    val transformedTargetEnds: DoubleArray,
    val centers: IntArray,
)

internal data class CueMatchResult(val steps: List<BacktrackStep>?, val tied: Boolean = false)

private const val BAND_RADIUS_CUES = 28

private const val SKIP_REFERENCE_COST = 1.35
private const val SKIP_TARGET_COST = 1.85
private const val GROUP_COMPLEXITY_COST = 0.10

private const val START_END_TOLERANCE_MS = 1_250.0
private const val MIDPOINT_TOLERANCE_MS = 1_500.0
private const val DURATION_TOLERANCE_MS = 2_000.0
private const val MAX_GROUP_COST = 8.0

private val groupShapes = arrayOf(
    GroupShape(referenceCount = 1, targetCount = 1),
    GroupShape(referenceCount = 1, targetCount = 2),
    GroupShape(referenceCount = 2, targetCount = 1),
    GroupShape(referenceCount = 1, targetCount = 3),
    GroupShape(referenceCount = 3, targetCount = 1),
    GroupShape(referenceCount = 2, targetCount = 2),
)

internal fun matchCueGroupsKotlin(
    input: CueMatchInput,
    cancellationCheck: (() -> Unit)?,
    requireUniqueEnd: Boolean = false,
): CueMatchResult {
    val referenceStarts = input.referenceStarts
    val referenceEnds = input.referenceEnds
    val estimatedEndPrefix = input.estimatedEndPrefix
    val transformedTargetStarts = input.transformedTargetStarts
    val transformedTargetEnds = input.transformedTargetEnds
    val centers = input.centers
    val referenceSize = referenceStarts.size
    val targetSize = transformedTargetStarts.size
    val rows = BandedDpRows(
        targetSize = targetSize,
        referenceSize = referenceSize,
        centers = centers,
    )
    // Preserve the legacy HashMap final-row iteration/tie behavior exactly while moving
    // the expensive full DP matrix to compact primitive storage.
    val finalRowCosts = HashMap<Int, Double>()
    rows.setStart()

    for (targetIndex in 0..targetSize) {
        cancellationCheck?.invoke()
        var referenceIndex = rows.minReachableReferenceIndex(targetIndex)
        if (referenceIndex < 0) continue

        val rowMax = rowMaxReferenceIndex(
            targetIndex = targetIndex,
            targetSize = targetSize,
            referenceSize = referenceSize,
            center = centers[targetIndex],
        )

        while (referenceIndex <= rowMax) {
            val cellIndex = rows.indexOf(targetIndex, referenceIndex)
            if (cellIndex >= 0 && rows.isReachable(cellIndex)) {
                val cellCost = rows.costs[cellIndex]

                if (referenceIndex < referenceSize && referenceIndex + 1 <= rowMax) {
                    relax(
                        rows = rows,
                        finalRowCosts = finalRowCosts,
                        finalTargetIndex = targetSize,
                        toTargetIndex = targetIndex,
                        toReferenceIndex = referenceIndex + 1,
                        candidateCost = cellCost + SKIP_REFERENCE_COST,
                        previousReferenceIndex = referenceIndex,
                        previousTargetIndex = targetIndex,
                        referenceCount = 1,
                        targetCount = 0,
                        step = Step.SKIP_REFERENCE,
                    )
                }

                if (targetIndex < targetSize &&
                    isWithinBand(referenceIndex, targetIndex + 1, centers, referenceSize)
                ) {
                    relax(
                        rows = rows,
                        finalRowCosts = finalRowCosts,
                        finalTargetIndex = targetSize,
                        toTargetIndex = targetIndex + 1,
                        toReferenceIndex = referenceIndex,
                        candidateCost = cellCost + SKIP_TARGET_COST,
                        previousReferenceIndex = referenceIndex,
                        previousTargetIndex = targetIndex,
                        referenceCount = 0,
                        targetCount = 1,
                        step = Step.SKIP_TARGET,
                    )
                }

                for (shape in groupShapes) {
                    val nextReferenceIndex = referenceIndex + shape.referenceCount
                    val nextTargetIndex = targetIndex + shape.targetCount
                    if (nextReferenceIndex > referenceSize || nextTargetIndex > targetSize) continue
                    if (!isWithinBand(nextReferenceIndex, nextTargetIndex, centers, referenceSize)) continue

                    val groupCost = groupCost(
                        referenceStarts = referenceStarts,
                        referenceEnds = referenceEnds,
                        estimatedEndPrefix = estimatedEndPrefix,
                        referenceIndex = referenceIndex,
                        referenceCount = shape.referenceCount,
                        transformedTargetStarts = transformedTargetStarts,
                        transformedTargetEnds = transformedTargetEnds,
                        targetIndex = targetIndex,
                        targetCount = shape.targetCount,
                    )
                    if (!groupCost.isFinite() || groupCost > MAX_GROUP_COST) continue

                    relax(
                        rows = rows,
                        finalRowCosts = finalRowCosts,
                        finalTargetIndex = targetSize,
                        toTargetIndex = nextTargetIndex,
                        toReferenceIndex = nextReferenceIndex,
                        candidateCost = cellCost + groupCost +
                            GROUP_COMPLEXITY_COST *
                            (shape.referenceCount + shape.targetCount - 2),
                        previousReferenceIndex = referenceIndex,
                        previousTargetIndex = targetIndex,
                        referenceCount = shape.referenceCount,
                        targetCount = shape.targetCount,
                        step = Step.GROUP,
                        localGroupCost = groupCost,
                    )
                }
            }
            referenceIndex++
        }
    }

    if (requireUniqueEnd && finalRowCosts.isNotEmpty()) {
        val best = finalRowCosts.values.min()
        if (finalRowCosts.values.count { it == best } != 1) return CueMatchResult(null, tied = true)
    }

    val finalEntry = finalRowCosts.entries.minByOrNull { it.value } ?: return CueMatchResult(null)
    return CueMatchResult(
        backtrack(
            rows = rows,
            finalReferenceIndex = finalEntry.key,
            finalTargetIndex = targetSize,
        ),
    )
}

private fun groupCost(
    referenceStarts: DoubleArray,
    referenceEnds: DoubleArray,
    estimatedEndPrefix: IntArray,
    referenceIndex: Int,
    referenceCount: Int,
    transformedTargetStarts: DoubleArray,
    transformedTargetEnds: DoubleArray,
    targetIndex: Int,
    targetCount: Int,
): Double {
    val referenceStart = referenceStarts[referenceIndex]
    val referenceEnd = referenceEnds[referenceIndex + referenceCount - 1]
    val targetStart = transformedTargetStarts[targetIndex]
    val targetEnd = transformedTargetEnds[targetIndex + targetCount - 1]

    val referenceDuration = max(1.0, referenceEnd - referenceStart)
    val targetDuration = max(1.0, targetEnd - targetStart)
    val referenceMid = (referenceStart + referenceEnd) * 0.5
    val targetMid = (targetStart + targetEnd) * 0.5

    val startError = abs(referenceStart - targetStart) / START_END_TOLERANCE_MS
    val endError = abs(referenceEnd - targetEnd) / START_END_TOLERANCE_MS
    val midpointError = abs(referenceMid - targetMid) / MIDPOINT_TOLERANCE_MS
    val durationError = abs(referenceDuration - targetDuration) / DURATION_TOLERANCE_MS
    val referenceEndEstimated =
        estimatedEndPrefix[referenceIndex + referenceCount] !=
            estimatedEndPrefix[referenceIndex]

    return if (referenceEndEstimated) {
        // MKV CueTime is authoritative even when CueDuration is absent. Keep the inferred
        // end useful, but do not let it outweigh the real embedded start timestamp.
        startError * 0.58 +
            endError * 0.16 +
            midpointError * 0.16 +
            durationError * 0.10
    } else {
        startError * 0.34 +
            endError * 0.34 +
            midpointError * 0.18 +
            durationError * 0.14
    }
}

private fun backtrack(
    rows: BandedDpRows,
    finalReferenceIndex: Int,
    finalTargetIndex: Int,
): List<BacktrackStep>? {
    val reversed = ArrayList<BacktrackStep>()
    var referenceIndex = finalReferenceIndex
    var targetIndex = finalTargetIndex
    var guard = 0
    val guardLimit = rows.rowCount * 8 + finalReferenceIndex * 2 + 32

    while (referenceIndex != 0 || targetIndex != 0) {
        if (++guard > guardLimit) return null
        val cellIndex = rows.indexOf(targetIndex, referenceIndex)
        if (cellIndex < 0 || !rows.isReachable(cellIndex)) return null

        val step = decodeStep(rows.stepCodes[cellIndex]) ?: return null
        if (step == Step.START) return null

        val previousReferenceIndex = rows.previousReferenceIndices[cellIndex]
        val previousTargetIndex = rows.previousTargetIndices[cellIndex]
        reversed += BacktrackStep(
            step = step,
            previousReferenceIndex = previousReferenceIndex,
            previousTargetIndex = previousTargetIndex,
            referenceCount = rows.referenceCounts[cellIndex].toInt(),
            targetCount = rows.targetCounts[cellIndex].toInt(),
            localGroupCost = rows.localGroupCosts[cellIndex],
        )
        referenceIndex = previousReferenceIndex
        targetIndex = previousTargetIndex
    }

    reversed.reverse()
    return reversed
}

private fun relax(
    rows: BandedDpRows,
    finalRowCosts: HashMap<Int, Double>,
    finalTargetIndex: Int,
    toTargetIndex: Int,
    toReferenceIndex: Int,
    candidateCost: Double,
    previousReferenceIndex: Int,
    previousTargetIndex: Int,
    referenceCount: Int,
    targetCount: Int,
    step: Step,
    localGroupCost: Double = 0.0,
) {
    val cellIndex = rows.indexOf(toTargetIndex, toReferenceIndex)
    if (cellIndex < 0) return

    val currentCost = rows.costs[cellIndex]
    if (!rows.isReachable(cellIndex) || candidateCost + 1e-9 < currentCost) {
        rows.write(
            cellIndex = cellIndex,
            targetIndex = toTargetIndex,
            referenceIndex = toReferenceIndex,
            cost = candidateCost,
            previousReferenceIndex = previousReferenceIndex,
            previousTargetIndex = previousTargetIndex,
            referenceCount = referenceCount,
            targetCount = targetCount,
            step = step,
            localGroupCost = localGroupCost,
        )
        if (toTargetIndex == finalTargetIndex) {
            finalRowCosts[toReferenceIndex] = candidateCost
        }
    }
}

private fun rowMaxReferenceIndex(
    targetIndex: Int,
    targetSize: Int,
    referenceSize: Int,
    center: Int,
): Int {
    if (targetIndex == 0) {
        return min(referenceSize, center + BAND_RADIUS_CUES)
    }
    if (targetIndex == targetSize) {
        return min(referenceSize, center + BAND_RADIUS_CUES)
    }
    return min(referenceSize, center + BAND_RADIUS_CUES)
}

private fun isWithinBand(
    referenceIndex: Int,
    targetIndex: Int,
    centers: IntArray,
    referenceSize: Int,
): Boolean {
    if (referenceIndex !in 0..referenceSize) return false
    val center = centers[targetIndex.coerceIn(0, centers.lastIndex)]
    return abs(referenceIndex - center) <= BAND_RADIUS_CUES || targetIndex == 0
}

private data class GroupShape(
    val referenceCount: Int,
    val targetCount: Int,
)

private const val DP_STEP_UNREACHABLE: Byte = 0
private const val DP_STEP_START: Byte = 1
private const val DP_STEP_GROUP: Byte = 2
private const val DP_STEP_SKIP_REFERENCE: Byte = 3
private const val DP_STEP_SKIP_TARGET: Byte = 4

internal enum class Step {
    START,
    GROUP,
    SKIP_REFERENCE,
    SKIP_TARGET,
}

private class BandedDpRows(
    targetSize: Int,
    referenceSize: Int,
    centers: IntArray,
) {
    val rowCount = targetSize + 1
    private val rowStarts = IntArray(rowCount)
    private val rowEnds = IntArray(rowCount)
    private val rowOffsets = IntArray(rowCount + 1)
    private val minReachableReferenceIndices = IntArray(rowCount) { Int.MAX_VALUE }

    val costs: DoubleArray
    val previousReferenceIndices: IntArray
    val previousTargetIndices: IntArray
    val referenceCounts: ByteArray
    val targetCounts: ByteArray
    val stepCodes: ByteArray
    val localGroupCosts: DoubleArray

    init {
        var totalCells = 0
        for (targetIndex in 0..targetSize) {
            val start =
                if (targetIndex == 0) {
                    0
                } else {
                    max(0, centers[targetIndex] - BAND_RADIUS_CUES)
                }
            val end =
                min(referenceSize, centers[targetIndex] + BAND_RADIUS_CUES)

            rowStarts[targetIndex] = start
            rowEnds[targetIndex] = end
            rowOffsets[targetIndex] = totalCells
            totalCells += end - start + 1
        }
        rowOffsets[rowCount] = totalCells

        costs = DoubleArray(totalCells) { Double.POSITIVE_INFINITY }
        previousReferenceIndices = IntArray(totalCells) { -1 }
        previousTargetIndices = IntArray(totalCells) { -1 }
        referenceCounts = ByteArray(totalCells)
        targetCounts = ByteArray(totalCells)
        stepCodes = ByteArray(totalCells)
        localGroupCosts = DoubleArray(totalCells)
    }

    fun setStart() {
        val cellIndex = indexOf(0, 0)
        check(cellIndex >= 0)
        costs[cellIndex] = 0.0
        stepCodes[cellIndex] = encodeStep(Step.START)
        minReachableReferenceIndices[0] = 0
    }

    fun indexOf(targetIndex: Int, referenceIndex: Int): Int {
        if (targetIndex !in 0 until rowCount) return -1
        val start = rowStarts[targetIndex]
        val end = rowEnds[targetIndex]
        if (referenceIndex < start || referenceIndex > end) return -1
        return rowOffsets[targetIndex] + referenceIndex - start
    }

    fun minReachableReferenceIndex(targetIndex: Int): Int {
        if (targetIndex !in 0 until rowCount) return -1
        val value = minReachableReferenceIndices[targetIndex]
        return if (value == Int.MAX_VALUE) -1 else value
    }

    fun isReachable(cellIndex: Int): Boolean =
        stepCodes[cellIndex] != DP_STEP_UNREACHABLE

    fun write(
        cellIndex: Int,
        targetIndex: Int,
        referenceIndex: Int,
        cost: Double,
        previousReferenceIndex: Int,
        previousTargetIndex: Int,
        referenceCount: Int,
        targetCount: Int,
        step: Step,
        localGroupCost: Double,
    ) {
        costs[cellIndex] = cost
        previousReferenceIndices[cellIndex] = previousReferenceIndex
        previousTargetIndices[cellIndex] = previousTargetIndex
        referenceCounts[cellIndex] = referenceCount.toByte()
        targetCounts[cellIndex] = targetCount.toByte()
        stepCodes[cellIndex] = encodeStep(step)
        localGroupCosts[cellIndex] = localGroupCost
        if (referenceIndex < minReachableReferenceIndices[targetIndex]) {
            minReachableReferenceIndices[targetIndex] = referenceIndex
        }
    }
}

private fun encodeStep(step: Step): Byte =
    when (step) {
        Step.START -> DP_STEP_START
        Step.GROUP -> DP_STEP_GROUP
        Step.SKIP_REFERENCE -> DP_STEP_SKIP_REFERENCE
        Step.SKIP_TARGET -> DP_STEP_SKIP_TARGET
    }

private fun decodeStep(code: Byte): Step? =
    when (code) {
        DP_STEP_START -> Step.START
        DP_STEP_GROUP -> Step.GROUP
        DP_STEP_SKIP_REFERENCE -> Step.SKIP_REFERENCE
        DP_STEP_SKIP_TARGET -> Step.SKIP_TARGET
        else -> null
    }

internal data class BacktrackStep(
    val step: Step,
    val previousReferenceIndex: Int,
    val previousTargetIndex: Int,
    val referenceCount: Int,
    val targetCount: Int,
    val localGroupCost: Double,
)
fun cueMatchesForParity(reference: String, target: String, estimated: String, band: String): List<String> {
    val input = matchFixture(reference, target, estimated, band) ?: return emptyList()
    val result = matchCueGroupsKotlin(input, null, requireUniqueEnd = true)
    if (result.tied) return listOf("tie")
    return result.steps.orEmpty().map { step ->
        listOf(step.step.ordinal, step.previousReferenceIndex, step.previousTargetIndex,
            step.referenceCount, step.targetCount, step.localGroupCost.toBits()).joinToString(",")
    }
}

private fun matchFixture(reference: String, target: String, estimated: String, band: String): CueMatchInput? {
    fun timeline(value: String): List<Pair<Double, Double>>? {
        val rows = value.split(';')
        if (rows.size !in 1..512) return null
        return rows.map { row ->
            val parts = row.split(':')
            if (parts.size != 2) return null
            val start = parts[0].toIntOrNull()?.toDouble() ?: return null
            val end = parts[1].toIntOrNull()?.toDouble() ?: return null
            start to end
        }
    }
    val ref = timeline(reference) ?: return null
    val tgt = timeline(target) ?: return null
    val prefix = IntArray(ref.size + 1)
    for (idx in ref.indices) prefix[idx + 1] = prefix[idx] + if (estimated.getOrNull(idx) == '1') 1 else 0
    val centers = if (band.isBlank()) {
        IntArray(tgt.size + 1) { i ->
            val value = if (i == tgt.size) tgt.last().second else tgt[i].first
            ref.indexOfFirst { it.first >= value }.takeIf { it >= 0 } ?: ref.size
        }
    } else {
        val fields = band.split(',')
        if (fields.size != tgt.size + 1) return null
        IntArray(fields.size) { index -> fields[index].toIntOrNull()?.takeIf { it in 0..ref.size } ?: return null }
    }
    return CueMatchInput(
        ref.map { it.first }.toDoubleArray(), ref.map { it.second }.toDoubleArray(), prefix,
        tgt.map { it.first }.toDoubleArray(), tgt.map { it.second }.toDoubleArray(), centers,
    )
}
