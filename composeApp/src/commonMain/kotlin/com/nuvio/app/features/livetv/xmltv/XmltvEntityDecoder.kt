package com.nuvio.app.features.livetv.xmltv

// JNI parity checks work in code units so even unpaired UTF-16 surrogates are preserved.
fun decodeXmlEntityUnits(value: List<Int>): List<Int> =
    decodeXmlEntities(CharArray(value.size) { value[it].toChar() }.concatToString()).map(Char::code)

internal fun decodeXmlEntities(value: String): String {
    if ('&' !in value) return value
    val builder = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char == '&') {
            // Only short entities are supported. Avoid rescanning the remaining text for every
            // literal ampersand in an imperfect guide.
            val last = minOf(value.lastIndex, index + 10)
            var semicolon = index + 1
            while (semicolon <= last && value[semicolon] != ';') semicolon++
            if (semicolon <= last) {
                val entity = value.substring(index + 1, semicolon)
                val decoded = when {
                    entity == "amp" -> "&"
                    entity == "lt" -> "<"
                    entity == "gt" -> ">"
                    entity == "quot" -> "\""
                    entity == "apos" -> "'"
                    entity.startsWith("#x") || entity.startsWith("#X") ->
                        entity.substring(2).toIntOrNull(16)?.let(::xmlCodePointToString)
                    entity.startsWith("#") -> entity.substring(1).toIntOrNull()?.let(::xmlCodePointToString)
                    else -> null
                }
                if (decoded != null) {
                    builder.append(decoded)
                    index = semicolon + 1
                    continue
                }
            }
        }
        builder.append(char)
        index++
    }
    return builder.toString()
}

private fun xmlCodePointToString(codePoint: Int): String? = when (codePoint) {
    in 0..0xFFFF -> codePoint.toChar().toString()
    in 0x10000..0x10FFFF -> {
        val value = codePoint - 0x10000
        charArrayOf(((value shr 10) + 0xD800).toChar(), ((value and 0x3FF) + 0xDC00).toChar()).concatToString()
    }
    else -> null
}
