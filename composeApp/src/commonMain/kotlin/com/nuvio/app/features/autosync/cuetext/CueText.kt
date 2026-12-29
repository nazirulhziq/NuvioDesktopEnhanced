package com.nuvio.app.features.autosync

internal const val MAX_CUE_TEXT_BATCH_CHARS = 4_000_000
internal const val MAX_CUE_TEXT_BATCH_SIZE = 128

private val inlineTimestamp = Regex("""<(?:\d+:)?\d{1,2}:\d{2}(?:[.,]\d+)?>""")
private val formattingTag = Regex("""</?[a-zA-Z0-9._-]+(?: [^>]*)?>""")
private val horizontalSpace = Regex("""[ \t]+""")

internal fun normalizeCueTextKotlin(
    text: String,
    whitespace: (Char) -> Boolean = Char::isWhitespace,
): String {
    return text
        .replace(inlineTimestamp, "")
        .replace(formattingTag, "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .lines()
        .map { it.replace(horizontalSpace, " ").trim(whitespace) }
        .filter { it.isNotEmpty() }
        .joinToString("\n")
}

internal fun normalizeCueTextBatchKotlin(texts: List<String>): List<String> =
    texts.map { normalizeCueTextKotlin(it) }

fun cueTextForParity(text: String): String = normalizeCueTextKotlin(text)

internal fun <Cue> normalizeParsedCueBatches(
    cues: List<Cue>,
    rawText: (Cue) -> String,
    withText: (Cue, String) -> Cue,
    cancellationCheck: (() -> Unit)?,
    native: (List<String>) -> List<String>?,
): List<Cue> = buildList(cues.size) {
    for (batch in cues.chunked(MAX_CUE_TEXT_BATCH_SIZE)) {
        cancellationCheck?.invoke()
        val texts = batch.map(rawText)
        val normalized = native(texts) ?: normalizeCueTextBatchKotlin(texts)
        normalized.forEachIndexed { index, text ->
            if (text.isNotEmpty()) add(withText(batch[index], text))
        }
    }
    cancellationCheck?.invoke()
}


internal fun cueTextBatchBoundaries(texts: List<String>): IntArray? {
    val ends = IntArray(texts.size)
    var length = 0
    texts.forEachIndexed { index, text ->
        if (text.length > MAX_CUE_TEXT_BATCH_CHARS - length) return null
        length += text.length
        ends[index] = length
    }
    return ends
}

internal fun unpackCueTextBatch(text: CharArray, ends: IntArray, expectedCount: Int): List<String>? {
    if (ends.size != expectedCount) return null
    val decoded = ArrayList<String>(expectedCount)
    var start = 0
    for (end in ends) {
        if (end !in start..text.size) return null
        decoded.add(text.concatToString(start, end))
        start = end
    }
    return decoded
}
