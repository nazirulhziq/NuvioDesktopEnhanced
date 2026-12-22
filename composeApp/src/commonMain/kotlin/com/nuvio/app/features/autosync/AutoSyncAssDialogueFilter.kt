package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue

/**
 * Keeps only the dialogue of an ASS/SSA subtitle for AutoSync's analysis.
 *
 * Fansub ASS files carry much more than dialogue: karaoke for the opening and ending, signs that
 * translate on-screen text, titles and notes. Another release of the same episode (the embedded
 * track, or another add-on subtitle) often has a different set of those, or none, so matching them
 * cue by cue only adds noise. Dialogue is what every release shares.
 *
 * Styles are classified first: a style is not dialogue when its name says so (sign, song, OP, ...),
 * when it is placed in the middle of the screen, or when most of its events are typeset (positioned,
 * animated, clipped, karaoke or drawings). Within dialogue styles, typeset events and events with an
 * Effect are dropped too. The filter only narrows what AutoSync compares; the subtitle that is shown
 * and retimed keeps every event.
 */
internal object AutoSyncAssDialogueFilter {
    private const val MIN_DIALOGUE_EVENTS = 20

    internal data class Style(val name: String, val alignment: Int?)

    internal data class Event(
        val startTimeMs: Long,
        val endTimeMs: Long,
        val style: String,
        val name: String,
        val effect: String,
        val rawText: String,
    )

    /**
     * The dialogue events among [events]. Falls back to every event when the classification leaves
     * too few to be the dialogue of a whole episode, so an unusual file is still analysed as before.
     */
    fun dialogueEvents(events: List<Event>, styles: List<Style>): List<Event> {
        if (events.size < MIN_DIALOGUE_EVENTS) return events
        val alignments = styles.associate { it.name.lowercase() to it.alignment }
        val texts = events.map { it.rawText }
        val typeset = markAssTypesetForPlatform(texts)
            ?: BooleanArray(texts.size) { assTypesetForParity(texts[it]) }
        val dialogue = selectAssDialogue(events, alignments, typeset, Event::style, Event::name, Event::effect)
        return if (dialogue.size < MIN_DIALOGUE_EVENTS) events else dialogue
    }

    /**
     * The likely dialogue of an embedded ASS/SSA track known only by its timing (the Matroska Cues
     * index has no styles or text). Karaoke and effects show up as runs of very short events or as
     * many events starting within a moment of each other, and signs or titles as events held far
     * longer than a line of dialogue; those are dropped. [estimatedEndStartsMs] are the starts whose
     * end was estimated rather than indexed, whose duration says nothing about the event. Falls back
     * to [cues] when too little would be left.
     */
    fun indexedDialogueCues(
        cues: List<SubtitleSyncCue>,
        estimatedEndStartsMs: Set<Long>,
    ): List<SubtitleSyncCue> =
        filterIndexedAssDialogueForPlatform(cues, estimatedEndStartsMs)
            ?: filterIndexedAssDialogueKotlin(cues, { it.startTimeMs }, { it.endTimeMs }, { it.startTimeMs in estimatedEndStartsMs })
}
