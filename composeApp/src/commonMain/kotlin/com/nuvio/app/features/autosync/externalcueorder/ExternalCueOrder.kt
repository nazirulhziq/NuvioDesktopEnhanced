package com.nuvio.app.features.autosync

private data class ExternalCueKey(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String,
)

internal fun <Cue> normalizeExternalCuesKotlin(
    cues: List<Cue>,
    startMs: (Cue) -> Long,
    endMs: (Cue) -> Long,
    text: (Cue) -> String,
): List<Cue> {
    if (cues.size < 2) return cues
    val sorted = cues.sortedBy(startMs)
    val seen = HashSet<ExternalCueKey>()
    val normalized = ArrayList<Cue>(sorted.size)
    for (cue in sorted) {
        if (seen.add(ExternalCueKey(startMs(cue), endMs(cue), text(cue)))) {
            normalized.add(cue)
        }
    }
    return normalized
}

fun externalCueOrderForParity(rawTimes: String, rawText: String): List<Int> {
    val times = rawTimes.split(',').mapNotNull { field ->
        field.takeIf { token ->
            token.all { it in '0'..'9' || it == '+' || it == '-' }
        }?.toLongOrNull()
    }
    val texts = rawText.split('\u001f')
    if (times.size % 2 != 0 || times.size / 2 != texts.size) return emptyList()
    val indices = List(texts.size) { it }
    return normalizeExternalCuesKotlin(
        indices,
        { times[it * 2] },
        { times[it * 2 + 1] },
        { texts[it] },
    )
}
