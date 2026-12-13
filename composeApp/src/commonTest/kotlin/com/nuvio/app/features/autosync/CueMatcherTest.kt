package com.nuvio.app.features.autosync

import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CueMatcherTest {
    @Test
    fun preservesGroupedCueShapeAndCost() {
        val input = CueMatchInput(
            doubleArrayOf(0.0, 1_100.0), doubleArrayOf(1_000.0, 3_000.0), intArrayOf(0, 0, 0),
            doubleArrayOf(0.0), doubleArrayOf(3_000.0), intArrayOf(0, 2),
        )
        val expected = CueMatchResult(listOf(BacktrackStep(Step.GROUP, 0, 0, 2, 1, 0.0)))
        assertEquals(expected, matchCueGroupsForPlatform(input, null) ?: matchCueGroupsKotlin(input, null))
    }

    @Test
    fun leavesExactEndTiesToKotlin() {
        val input = CueMatchInput(
            doubleArrayOf(0.0), doubleArrayOf(1_000.0), intArrayOf(0, 0),
            doubleArrayOf(23.0), doubleArrayOf(5_587.0), intArrayOf(1, 1),
        )
        assertTrue(matchCueGroupsKotlin(input, null, requireUniqueEnd = true).tied)
        assertNull(matchCueGroupsForPlatform(input, null))
        assertTrue(matchCueGroupsKotlin(input, null).steps.orEmpty().isNotEmpty())
    }

    @Test
    fun propagatesCancellationThroughEitherBackend() {
        val input = CueMatchInput(
            doubleArrayOf(0.0), doubleArrayOf(1_000.0), intArrayOf(0, 0),
            doubleArrayOf(0.0), doubleArrayOf(1_000.0), intArrayOf(0, 1),
        )
        val check: () -> Unit = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> {
            matchCueGroupsForPlatform(input, check) ?: matchCueGroupsKotlin(input, check)
        }
    }
}
