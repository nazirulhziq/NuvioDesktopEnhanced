package com.nuvio.app.features.autosync

import com.nuvio.app.features.livetv.WindowsPilot
import com.nuvio.app.features.player.SubtitleSyncCue

internal actual fun filterIndexedAssDialogueForPlatform(
    cues: List<SubtitleSyncCue>,
    estimatedEndStartsMs: Set<Long>,
): List<SubtitleSyncCue>? {
    if (cues.size !in 256..100_000 || System.getProperty("nuvio.autosync.indexedassdialogue.rust") != "on") return null
    return DesktopIndexedAssDialogue.filter(cues, estimatedEndStartsMs)
}

internal object DesktopIndexedAssDialogue {
    private val available by lazy {
        try {
            WindowsPilot.load("autosync_indexed_ass_dialogue")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun filter(cues: List<SubtitleSyncCue>, estimatedEndStartsMs: Set<Long>): List<SubtitleSyncCue>? {
        if (!available) return null
        val fields = LongArray(cues.size * 3)
        cues.forEachIndexed { index, cue ->
            val offset = index * 3
            fields[offset] = cue.startTimeMs
            fields[offset + 1] = cue.endTimeMs
            fields[offset + 2] = if (cue.startTimeMs in estimatedEndStartsMs) 1L else 0L
        }
        val selected = try {
            filterNative(fields)
        } catch (_: LinkageError) {
            null
        } ?: return null
        if (selected.isEmpty()) return cues
        return selected.map { cues[it] }
    }

    @JvmStatic
    private external fun filterNative(fields: LongArray): IntArray?
}

internal fun verifyIndexedAssDialoguePilot() {
    val cues = List(280) { i ->
        val start = if (i < 5) i * 200L else i * 3000L
        val duration = if (i == 13 || i == 14) 299L else 1200L
        SubtitleSyncCue(start, start + duration, "cue $i")
    }.reversed()
    val estimated = setOf(14 * 3000L)
    val before = System.nanoTime()
    val kotlin = filterIndexedAssDialogueKotlin(cues, { it.startTimeMs }, { it.endTimeMs }, { it.startTimeMs in estimated })
    check(kotlin.size == 274 && kotlin.first().startTimeMs == 15_000L && kotlin.any { it.startTimeMs == 42_000L })
    val rust = filterIndexedAssDialogueForPlatform(cues, estimated)
    if (rust != null) check(rust == kotlin)
    WindowsPilot.record("IndexedAssDialogue", when {
        rust != null -> "Rust"
        WindowsPilot.engine == "Rust" -> "fallback"
        else -> "Kotlin"
    }, before)
}
