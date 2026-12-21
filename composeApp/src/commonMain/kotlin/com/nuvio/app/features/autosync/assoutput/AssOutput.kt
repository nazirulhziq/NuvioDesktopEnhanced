package com.nuvio.app.features.autosync

internal const val ASS_REWRITE_FIELDS = 6

internal fun rewriteAssOutputKotlin(text: String, edits: LongArray): String = buildString(text.length) {
    var cursor = 0
    fun replace(from: Int, to: Int, time: Long) {
        append(text, cursor, from)
        append(formatAssTime(time))
        cursor = to
    }
    for (offset in edits.indices step ASS_REWRITE_FIELDS) {
        val startFrom = edits[offset].toInt()
        val startTo = edits[offset + 1].toInt()
        val endFrom = edits[offset + 2].toInt()
        val endTo = edits[offset + 3].toInt()
        val start = edits[offset + 4]
        val end = edits[offset + 5].coerceAtLeast(start + 10L)
        when {
            startFrom == endFrom -> replace(endFrom, endTo, end)
            startFrom < endFrom -> {
                replace(startFrom, startTo, start)
                replace(endFrom, endTo, end)
            }
            else -> {
                replace(endFrom, endTo, end)
                replace(startFrom, startTo, start)
            }
        }
    }
    append(text, cursor, text.length)
}

private fun formatAssTime(ms: Long): String {
    fun Long.pad(): String = toString().padStart(2, '0')
    val centis = (ms + 5L) / 10L
    return "${centis / 360_000L}:${((centis / 6_000L) % 60L).pad()}:" +
        "${((centis / 100L) % 60L).pad()}.${(centis % 100L).pad()}"
}

fun assOutputForParity(text: String, editText: String): List<String> {
    val edits = editText.split(',').mapNotNull { it.toLongOrNull() }.toLongArray()
    if (edits.size % ASS_REWRITE_FIELDS != 0) return emptyList()
    var previousEnd = 0L
    for (i in edits.indices step ASS_REWRITE_FIELDS) {
        val a = edits[i]
        val b = edits[i + 1]
        val c = edits[i + 2]
        val d = edits[i + 3]
        if (minOf(a, c) < previousEnd || a > b || c > d || maxOf(b, d) > text.length) return emptyList()
        if (a < c && b > c || c < a && d > a) return emptyList()
        previousEnd = if (a == c) d else maxOf(b, d)
    }
    return listOf(rewriteAssOutputKotlin(text, edits))
}
