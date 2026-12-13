package com.nuvio.app.features.autosync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ActivityTimelineRankingTest {
    @Test
    fun preservesPackedWordBoundariesAndTrailingBin() {
        val result = assertNotNull(buildActivityTimelineKotlin(2, 1.0, 100, { if (it == 0) 0 else 6_300 },
            { if (it == 0) 100 else 6_500 }))
        assertContentEquals(longArrayOf(Long.MIN_VALUE or 1L, 1), result.packed)
        assertContentEquals(intArrayOf(1, 2, 3, 3), result.prefix.copyOfRange(63, 67))
        assertEquals(64, result.lastActive)
        assertEquals(65, result.lastBin)
        assertNull(buildActivityTimelineKotlin(1, 1.0, 100, { 28_800_001 }, { 28_800_002 }))
    }

    @Test
    fun ranksTiedOffsetsInOriginalOrderAndStopsAtMissingScores() {
        val sweeps = listOf(
            CoarseScoreSweep(1.0, -2, doubleArrayOf(0.8, 0.799, Double.NaN, 0.79)),
            CoarseScoreSweep(0.96, -2, doubleArrayOf(0.8, Double.NaN, 0.75)),
        )
        val result = assertNotNull(selectCoarseTransform(sweeps, 2_000_000.0))
        assertEquals(CoarseSelection(-1_000, 1.0, 0.8, 0.0, -1_000, -500), result)
        assertNull(selectCoarseTransform(listOf(CoarseScoreSweep(1.0, 0, doubleArrayOf(Double.NaN))), 0.0))
    }
}
