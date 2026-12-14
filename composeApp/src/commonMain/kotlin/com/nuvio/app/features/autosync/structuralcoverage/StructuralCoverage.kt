package com.nuvio.app.features.autosync

internal inline fun structuralCoverageKotlin(
    targetSize: Int,
    groupCount: Int,
    startAt: (Int) -> Int,
    countAt: (Int) -> Int,
    costAt: (Int) -> Double,
): Int {
    if (targetSize < 4 || groupCount == 0) return 0
    val matched = BooleanArray(targetSize)
    val costs = Array(3) { mutableListOf<Double>() }
    for (index in 0 until groupCount) {
        val start = startAt(index)
        val count = countAt(index)
        val end = (start + count).coerceAtMost(targetSize)
        for (cue in start until end) matched[cue] = true
        val midpoint = start + (count - 1) / 2
        val segment = ((midpoint.toLong() * 3L) / targetSize).toInt().coerceIn(0, 2)
        costs[segment] += costAt(index)
    }

    var passed = 0
    for (segment in 0..2) {
        val start = segment * targetSize / 3
        val end = if (segment == 2) targetSize else (segment + 1) * targetSize / 3
        val length = (end - start).coerceAtLeast(1)
        var matchedCount = 0
        for (index in start until end) if (matched[index]) matchedCount++
        val coverage = matchedCount.toDouble() / length
        val segmentCosts = costs[segment]
        val averageCost = if (segmentCosts.isEmpty()) Double.POSITIVE_INFINITY else segmentCosts.average()
        if (coverage >= 0.72 && averageCost <= 1.35 && segmentCosts.size >= minOf(4, length)) {
            passed++
        }
    }
    return passed
}

fun structuralCoverageForParity(targetSize: Int, groupText: String): Int {
    if (targetSize !in 4..40_000) return 0
    var last = 0
    val groups = groupText.split(';').map { group ->
        val fields = group.split(',').mapNotNull { it.toIntOrNull() }
        if (fields.size != 3) return 0
        val (start, count, _) = fields
        if (count !in 1..3 || start < last || start > targetSize - count) return 0
        last = start + count
        fields
    }
    return structuralCoverageKotlin(targetSize, groups.size,
        { groups[it][0] }, { groups[it][1] }, { groups[it][2] / 100.0 })
}
