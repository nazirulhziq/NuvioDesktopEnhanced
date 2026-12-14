package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot

internal actual fun summarizeCueMatchesForPlatform(
    referenceStarts: DoubleArray,
    targetStarts: DoubleArray,
    groups: List<AutoSyncCueGroup>,
): CueMatchSummary? {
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
    ): CueMatchSummary? {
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
            summarizeNative(referenceStarts, targetStarts, wire)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (result.size != 11) return null
        return CueMatchSummary(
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
    }

    @JvmStatic
    private external fun summarizeNative(
        referenceStarts: DoubleArray,
        targetStarts: DoubleArray,
        groups: LongArray,
    ): DoubleArray?
}

internal fun verifyCueMatchSummaryPilot() {
    val reference = doubleArrayOf(0.0, 20.0, 40.0)
    val target = doubleArrayOf(0.0, 12.0, 26.0, 32.0, 49.0, 53.0, 64.0, 80.0)
    val groups = listOf(AutoSyncCueGroup(0, 1, 1, 2, 1.0), AutoSyncCueGroup(2, 1, 4, 1, 5.0))
    val before = System.nanoTime()
    val native = summarizeCueMatchesForPlatform(reference, target, groups)
    val expected = summarizeCueMatchesKotlin(reference, target, groups)
    check(expected == CueMatchSummary(3, 2, 3, 3.0, 12.0, 1, 1, 0, 0, 0, 0))
    if (native != null) check(native == expected)
    WindowsPilot.record("CueMatchSummary", when {
        native != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
