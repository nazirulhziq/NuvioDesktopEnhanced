package com.nuvio.app.features.autosync

private val wordSeparator = Regex("\\s+")
private const val ALLOWED_PUNCTUATION = "<i></i>-.,!?:'\"<>/\\_()"

internal fun countSubtitleEncodingWordsKotlin(
    text: String,
    isLetter: (Char) -> Boolean = Char::isLetter,
): Long {
    val words = text.split(wordSeparator).filter { word ->
        word.length >= 2 && word.any(isLetter)
    }
    val likelyMojibake = words.count { word ->
        word.all { char -> char in '\u00e0'..'\u00fa' || char in ALLOWED_PUNCTUATION }
    }
    return (words.size.toLong() shl 32) or likelyMojibake.toLong()
}

internal fun shouldTrySubtitleEncodingRepair(counts: Long, isHebrewHint: Boolean): Boolean {
    val words = (counts ushr 32).toInt()
    val likelyMojibake = counts.toInt()
    val threshold = if (isHebrewHint) 5 else 10
    // Compare as longs so the ratio also holds for very long input.
    return likelyMojibake >= threshold && likelyMojibake.toLong() * 2 >= words
}

fun subtitleEncodingWordsForParity(text: String, letters: String): List<Int> {
    val counts = countSubtitleEncodingWordsKotlin(text) { it in letters }
    return listOf((counts ushr 32).toInt(), counts.toInt())
}
