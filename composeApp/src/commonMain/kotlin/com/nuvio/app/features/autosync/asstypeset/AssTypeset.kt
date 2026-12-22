package com.nuvio.app.features.autosync

// Override tags that position, animate, clip, or draw text, and karaoke tags.
private val assTypesetTag = Regex(
    """\\(?:pos|move|org|i?clip)\s*\(|\\t\s*\(|\\p[1-9]|\\[kK][fo]?\d|\\fr[xyz]?-?\d|\\fa[xy]""",
)

fun assTypesetForParity(text: String): Boolean = assTypesetTag.containsMatchIn(text)

private val nonDialogueName = Regex(
    """(?:^|[^a-z])(?:signs?|songs?|lyrics?|karaoke|kara|kfx|fx|op|ed|opening|ending|insert|""" +
        """romaji|kanji|title|eyecatch|preview|next|logo|credits?|staff|notes?|tl ?note|""" +
        """typeset|ts|ruby|furigana|screen|text)(?:$|[^a-z])""",
)
private val dialogueName = Regex(
    """(?:^|[^a-z])(?:default|main|dialog|dialogue|dial|italics?|flashback|thoughts?|""" +
        """internal|narrat\w*|overlap|top|alt|sub|subs|subtitles?)(?:$|[^a-z])""",
)

internal fun <Event> selectAssDialogue(
    events: List<Event>,
    alignments: Map<String, Int?>,
    typeset: BooleanArray,
    style: (Event) -> String,
    actor: (Event) -> String,
    effect: (Event) -> String,
): List<Event> {
    val eventIndicesByStyle = events.indices.groupBy { style(events[it]).lowercase() }
    val dialogueStyles = eventIndicesByStyle
        .filter { (name, indices) ->
            isDialogueStyle(name, alignments[name], indices.count { typeset[it] }, indices.size)
        }
        .keys
    return events.filterIndexed { index, event ->
        style(event).lowercase() in dialogueStyles && !typeset[index] &&
            isDialogueEvent(actor(event), effect(event))
    }
}

private fun isDialogueStyle(name: String, alignment: Int?, typesetCount: Int, eventCount: Int): Boolean {
    val namedDialogue = dialogueName.containsMatchIn(name)
    if (!namedDialogue && nonDialogueName.containsMatchIn(name)) return false
    // Numpad alignment: 4-6 is the middle row, where dialogue is not placed.
    if (!namedDialogue && alignment in 4..6) return false
    return typesetCount < eventCount * 0.5
}

private fun isDialogueEvent(name: String, effect: String): Boolean {
    if (effect.isNotBlank()) return false
    val actor = name.lowercase()
    return actor.isEmpty() || dialogueName.containsMatchIn(actor) || !nonDialogueName.containsMatchIn(actor)
}
