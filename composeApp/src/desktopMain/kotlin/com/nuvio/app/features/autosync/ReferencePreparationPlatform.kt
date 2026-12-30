package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun orderReferenceRowsForPlatform(size: Int, rowAt: (Int) -> ReferenceRankRow): IntArray? {
    if (System.getProperty("nuvio.autosync.referenceprep.rust") != "on") return null
    if (size < 20 && System.getProperty("nuvio.autosync.referenceprep.experimental") != "on") return null
    return DesktopReferencePreparation.order(size, rowAt)
}

internal actual fun deduplicateReferenceCuesForPlatform(
    cues: List<SubtitleSyncCue>,
    normalizedText: (String) -> String,
): List<SubtitleSyncCue>? {
    if (System.getProperty("nuvio.autosync.referenceprep.rust") != "on") return null
    if (System.getProperty("nuvio.autosync.referenceprep.experimental") != "on") return null
    return DesktopReferencePreparation.deduplicate(cues, normalizedText)
}

internal object DesktopReferencePreparation {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_reference_preparation")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun order(size: Int, rowAt: (Int) -> ReferenceRankRow): IntArray? {
        if (!available || size !in 0..1000) return null
        val packed = LongArray(size * 5)
        val keys = StringBuilder()
        for (index in 0 until size) {
            val row = rowAt(index)
            if (row.key.length > 65_536 - keys.length) return null
            keys.append(row.key)
            val slot = index * 5
            packed[slot] = if (row.promoted) 1L else 0L
            packed[slot + 1] = row.affinity.toBits()
            packed[slot + 2] = row.suitability.toBits()
            packed[slot + 3] = if (row.sdh) 1L else 0L
            packed[slot + 4] = row.key.length.toLong()
        }
        val picked = try {
            orderNative(packed, keys.toString().toCharArray())
        } catch (_: LinkageError) {
            null
        } ?: return null
        return picked.takeIf { it.size == size && validIndices(it, size) }
    }

    fun deduplicate(cues: List<SubtitleSyncCue>, normalize: (String) -> String): List<SubtitleSyncCue>? {
        if (!available || cues.size > 20_000) return null
        val textIds = mutableMapOf<String, Long>()
        val packed = LongArray(cues.size * 2)
        for ((index, cue) in cues.withIndex()) {
            val slot = index * 2
            packed[slot] = cue.startTimeMs
            packed[slot + 1] = if (cue.text.isBlank()) 0L else textIds.getOrPut(normalize(cue.text)) { textIds.size + 1L }
        }
        val picked = try {
            dedupNative(packed)
        } catch (_: LinkageError) {
            null
        } ?: return null
        return if (validIndices(picked, cues.size)) picked.map(cues::get) else null
    }

    private fun validIndices(indices: IntArray, size: Int): Boolean {
        val seen = BooleanArray(size)
        for (index in indices) {
            if (index !in 0 until size || seen[index]) return false
            seen[index] = true
        }
        return true
    }

    @JvmStatic
    private external fun orderNative(rows: LongArray, keys: CharArray): IntArray?

    @JvmStatic
    private external fun dedupNative(rows: LongArray): IntArray?
}

internal fun verifyReferencePreparationPilot() {
    val before = System.nanoTime()
    val ranked = listOf(
        ReferenceRankRow(false, 0.4, 0.6, false, "SD"),
        ReferenceRankRow(true, 0.3, 0.3, true, "Preferred"),
        ReferenceRankRow(false, 0.4, 0.6, false, "AD"),
    )
    val cues = listOf(SubtitleSyncCue(500, 900, "Line"), SubtitleSyncCue(400, 850, ""), SubtitleSyncCue(520, 950, "line"))
    val expectedOrder = orderReferenceRowsKotlin(ranked)
    check(expectedOrder == listOf(1, 2, 0))
    check(deduplicateReferenceRowsKotlin(longArrayOf(500, 400, 520), intArrayOf(1, 0, 1)) == listOf(0))
    val enabled = WindowsPilot.engine == "Rust"
    val order = if (enabled) DesktopReferencePreparation.order(ranked.size, ranked::get) else null
    val deduplicated = if (enabled) DesktopReferencePreparation.deduplicate(cues, String::lowercase) else null
    if (order != null && deduplicated != null) {
        check(order.toList() == expectedOrder && deduplicated == listOf(cues[0]))
    }
    WindowsPilot.record("ReferencePreparation", when {
        order != null && deduplicated != null -> "Rust"
        enabled -> "fallback"
        else -> "Kotlin"
    }, before)
}
