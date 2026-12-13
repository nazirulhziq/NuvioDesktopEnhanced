package com.nuvio.app.features.autosync

import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoarseActivityScoresTest {
    @Test
    fun keepsScoreOrderAcrossBatches() {
        val reference = activityFromFixture("0100101".repeat(96))
        val target = activityFromFixture("011".repeat(101))
        val offsets = -320..720
        val actual = mutableListOf<Pair<Int, Long>>()
        forEachCoarseActivityScore(reference, target, offsets, null) { offset, value ->
            actual += offset to value.toBits()
        }
        val expected = offsets.mapNotNull { offset ->
            scoreActivityOffsetKotlin(reference, target, offset)?.let { offset to it.toBits() }
        }
        assertEquals(expected, actual)
    }

    @Test
    fun stopsAtTheCallerCancellationCheck() {
        val reference = activityFromFixture("1".repeat(320))
        val target = activityFromFixture("1".repeat(200))
        var checks = 0
        var scores = 0
        assertFailsWith<CancellationException> {
            forEachCoarseActivityScore(reference, target, 0..100, {
                if (++checks == 2) throw CancellationException("Cancelled by caller")
            }) { _, _ -> scores++ }
        }
        assertEquals(64, scores)
    }
}
