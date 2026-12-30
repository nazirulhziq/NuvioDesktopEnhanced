package com.nuvio.app.features.autosync

internal const val MIN_TARGET_COVERAGE = 0.84
internal const val MIN_MATCHED_TARGET_CUES = 20
internal const val MAX_AVERAGE_GROUP_COST = 2.35
internal const val MAX_LONGEST_TARGET_SKIP_RUN = 12
internal const val ACTIVITY_MIN_SCORE = 0.55
internal const val ACTIVITY_MIN_MARGIN = 0.02
internal const val SMALL_SAMPLE_CUE_LIMIT = 8
internal const val SMALL_SAMPLE_ACTIVITY_MIN_SCORE = 0.72
internal const val SMALL_SAMPLE_ACTIVITY_MIN_MARGIN = 0.03
internal const val SMALL_SAMPLE_REQUIRED_COVERAGE_SEGMENTS = 2
internal const val DISCOVERED_MIN_TARGET_COVERAGE = 0.90
internal const val DISCOVERED_MAX_AVERAGE_GROUP_COST = 1.10
internal const val DISCOVERED_MIN_SIMPLE_GROUP_RATIO = 0.55

internal const val FINAL_IGNORE_LOCAL_SKIP = 1
internal const val FINAL_ACTIVITY_SCORE = 2
internal const val FINAL_ACTIVITY_MARGIN = 4
internal const val FINAL_COVERAGE_SEGMENTS = 8
internal const val FINAL_TARGET_COVERAGE = 16
internal const val FINAL_AVERAGE_COST = 32
internal const val FINAL_SIMPLE_RATIO = 64

internal fun finalConfidenceFlagsKotlin(
    targetSize: Int,
    skippedTarget: Int,
    longestSkip: Int,
    confident: Boolean,
    delayOnly: Boolean,
    allowAmbiguousMargin: Boolean,
    segments: Int,
    targetCoverage: Double,
    averageCost: Double,
    activityScore: Double,
    activityMargin: Double,
    simpleRatio: Double,
): Int {
    val smallSample = targetSize < SMALL_SAMPLE_CUE_LIMIT
    val requiredScore = if (smallSample) SMALL_SAMPLE_ACTIVITY_MIN_SCORE else ACTIVITY_MIN_SCORE
    val requiredMargin = if (smallSample) SMALL_SAMPLE_ACTIVITY_MIN_MARGIN else ACTIVITY_MIN_MARGIN
    val requiredSegments = if (smallSample) SMALL_SAMPLE_REQUIRED_COVERAGE_SEGMENTS else 3
    var flags = 0
    if (!confident && longestSkip > MAX_LONGEST_TARGET_SKIP_RUN &&
        targetSize - skippedTarget >= minOf(MIN_MATCHED_TARGET_CUES, targetSize) &&
        targetCoverage >= MIN_TARGET_COVERAGE && averageCost <= MAX_AVERAGE_GROUP_COST
    ) {
        flags = flags or FINAL_IGNORE_LOCAL_SKIP
    }
    if (activityScore < requiredScore) flags = flags or FINAL_ACTIVITY_SCORE
    if (!(activityMargin >= requiredMargin || (delayOnly && allowAmbiguousMargin))) flags = flags or FINAL_ACTIVITY_MARGIN
    if (segments < requiredSegments) flags = flags or FINAL_COVERAGE_SEGMENTS
    if (targetCoverage < DISCOVERED_MIN_TARGET_COVERAGE) flags = flags or FINAL_TARGET_COVERAGE
    if (averageCost > DISCOVERED_MAX_AVERAGE_GROUP_COST) flags = flags or FINAL_AVERAGE_COST
    if (simpleRatio < DISCOVERED_MIN_SIMPLE_GROUP_RATIO) flags = flags or FINAL_SIMPLE_RATIO
    return flags
}

internal fun delayCueStartKotlin(start: Long, offset: Long): Long = (start + offset).coerceAtLeast(0L)

internal fun delayCueEndKotlin(end: Long, offset: Long, shiftedStart: Long): Long =
    (end + offset).coerceAtLeast(shiftedStart + 1L)

fun delayFinalizationForParity(raw: String, mode: String): List<Long> {
    val values = raw.split(',').mapNotNull { it.toLongOrNull() }
    return when (mode) {
        "confidence" -> {
            if (values.size != 12) return emptyList()
            val flags = finalConfidenceFlagsKotlin(
                values[0].toInt(), values[1].toInt(), values[2].toInt(),
                values[3] != 0L, values[4] != 0L, values[5] != 0L, values[6].toInt(),
                Double.fromBits(values[7]), Double.fromBits(values[8]), Double.fromBits(values[9]),
                Double.fromBits(values[10]), Double.fromBits(values[11]),
            )
            listOf(flags.toLong())
        }
        "shift" -> {
            if (values.isEmpty() || values.size % 2 == 0) return emptyList()
            buildList {
                val offset = values[0]
                for (index in 1 until values.size step 2) {
                    val shifted = delayCueStartKotlin(values[index], offset)
                    add(shifted)
                    add(delayCueEndKotlin(values[index + 1], offset, shifted))
                }
            }
        }
        else -> emptyList()
    }
}
