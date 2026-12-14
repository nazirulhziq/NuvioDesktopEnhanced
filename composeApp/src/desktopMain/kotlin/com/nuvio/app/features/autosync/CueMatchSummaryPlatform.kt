package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun summarizeCueMatchesWithCoverageForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    groups: List<AutoSyncCueGroup>,
): CueMatchSummaryResult? {
    if (System.getProperty("nuvio.autosync.summary.rust") != "on") return null
    return DesktopCueMatchSummary.summarize(referenceStarts, targetStarts, groups)
}

internal object DesktopCueMatchSummary {
    private const val GROUP_FIELDS = 5
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_match_summary")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun summarize(
        referenceStarts: DoubleArray,
        targetStarts: DoubleArray,
        groups: List<AutoSyncCueGroup>,
    ): CueMatchSummaryResult? {
        if (!available || groups.isEmpty() || groups.size > Int.MAX_VALUE / GROUP_FIELDS) return null
        val wire = LongArray(groups.size * GROUP_FIELDS)
        for ((index, group) in groups.withIndex()) {
            val offset = index * GROUP_FIELDS
            wire[offset] = group.referenceStartIndex.toLong()
            wire[offset + 1] = group.referenceCount.toLong()
            wire[offset + 2] = group.targetStartIndex.toLong()
            wire[offset + 3] = group.targetCount.toLong()
            wire[offset + 4] = group.cost.toRawBits()
        }
        val result = try {
            summarizeWithCoverageNative(
                referenceStarts, targetStarts, wire, System.getProperty("nuvio.autosync.coverage.rust") == "on",
            )
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (result.size != 12) return null
        val summary = CueMatchSummary(
            matchedTarget = result[0].toInt(),
            matchedReference = result[1].toInt(),
            longestTargetSkip = result[2].toInt(),
            averageCost = result[3],
            medianResidualMs = result[4],
            oneToOne = result[5].toInt(),
            oneToTwo = result[6].toInt(),
            twoToOne = result[7].toInt(),
            oneToThree = result[8].toInt(),
            threeToOne = result[9].toInt(),
            twoToTwo = result[10].toInt(),
        )
        return CueMatchSummaryResult(summary, result[11].toInt().takeIf { it >= 0 })
    }

    @JvmStatic
    private external fun summarizeWithCoverageNative(
        referenceStarts: DoubleArray,
        targetStarts: DoubleArray,
        groups: LongArray,
        coverage: Boolean,
    ): DoubleArray?
}

internal fun verifyCueMatchSummaryPilot() {
    val reference = doubleArrayOf(0.0, 20.0, 40.0)
    val target = doubleArrayOf(0.0, 12.0, 26.0, 32.0, 49.0, 53.0, 64.0, 80.0)
    val groups = listOf(AutoSyncCueGroup(0, 1, 1, 2, 1.0), AutoSyncCueGroup(2, 1, 4, 1, 5.0))
    val before = System.nanoTime()
    val native = summarizeCueMatchesWithCoverageForPlatform(reference, target, groups)
    val expected = summarizeCueMatchesKotlin(reference, target, groups)
    check(expected == CueMatchSummary(3, 2, 3, 3.0, 12.0, 1, 1, 0, 0, 0, 0))
    if (native != null) check(native.summary == expected)
    WindowsPilot.record("CueMatchSummary", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}


internal fun verifyStructuralCoveragePilot() {
    val starts = DoubleArray(12) { it * 1_000.0 }
    val groups = List(12) { AutoSyncCueGroup(it, 1, it, 1, if (it < 4) 1.40 else 1.20) }
    val before = System.nanoTime()
    val native = summarizeCueMatchesWithCoverageForPlatform(starts, starts, groups)?.structuralCoverage
    val expected = structuralCoverageKotlin(12, groups.size, { groups[it].targetStartIndex },
        { groups[it].targetCount }, { groups[it].cost })
    check(expected == 2 && (native == null || native == expected))
    WindowsPilot.record("StructuralCoverage", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
