package com.nuvio.app.features.livetv

internal fun scanXmltvGuideKotlin(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
    decodeEntities: (String) -> String,
    onChannel: (String, List<String>) -> Unit,
    onProgramme: (String, LiveTvEpgProgram) -> Unit,
) {
    var index = 0
    while (true) {
        val start = xml.indexOf("<channel", index)
        if (start < 0) break
        if (!isXmlTagBoundary(xml.getOrNull(start + 8))) {
            index = start + 8
            continue
        }
        val tagEnd = xml.indexOf('>', start)
        if (tagEnd < 0) break
        val openTag = xml.substring(start, tagEnd)
        val selfClosing = openTag.endsWith('/')
        val close = if (selfClosing) tagEnd else xml.indexOf("</channel>", tagEnd).takeIf { it >= 0 } ?: break
        index = close + 1
        val id = readXmlAttribute(openTag, "id")?.let(decodeEntities)?.trim()?.takeIf(String::isNotBlank) ?: continue
        val names = if (selfClosing) emptyList() else {
            readXmlElementTexts(xml.substring(tagEnd + 1, close), "display-name", decodeEntities)
        }
        onChannel(id, names)
    }

    index = 0
    while (true) {
        val start = xml.indexOf("<programme", index)
        if (start < 0) break
        if (!isXmlTagBoundary(xml.getOrNull(start + 10))) {
            index = start + 10
            continue
        }
        val tagEnd = xml.indexOf('>', start)
        if (tagEnd < 0) break
        val openTag = xml.substring(start, tagEnd)
        val selfClosing = openTag.endsWith('/')
        val close = if (selfClosing) tagEnd else xml.indexOf("</programme>", tagEnd).takeIf { it >= 0 } ?: break
        index = close + 1
        if (selfClosing) continue
        val channel = readXmlAttribute(openTag, "channel")?.let(decodeEntities)?.trim()?.takeIf(String::isNotBlank) ?: continue
        val startMillis = readXmlAttribute(openTag, "start")?.let(::parseXmltvTime) ?: continue
        val stopMillis = readXmlAttribute(openTag, "stop")?.let(::parseXmltvTime)
        if (startMillis > windowEndMillis) continue
        if (stopMillis != null && stopMillis < windowStartMillis) continue
        val body = xml.substring(tagEnd + 1, close)
        val title = readXmlElementTexts(body, "title", decodeEntities, limit = 1).firstOrNull() ?: continue
        onProgramme(channel, LiveTvEpgProgram(
            title = title,
            startMillis = startMillis,
            endMillis = stopMillis ?: -1L,
            description = readXmlElementTexts(body, "desc", decodeEntities, limit = 1).firstOrNull(),
            category = readXmlElementTexts(body, "category", decodeEntities, limit = 1).firstOrNull(),
        ))
    }
}

internal fun parseXmltvTime(value: String): Long? {
    val trimmed = value.trim()
    val digits = trimmed.takeWhile(Char::isDigit)
    if (digits.length < 12) return null
    val year = digits.substring(0, 4).toIntOrNull() ?: return null
    val month = digits.substring(4, 6).toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    val day = digits.substring(6, 8).toIntOrNull()?.takeIf { it in 1..31 } ?: return null
    val hour = digits.substring(8, 10).toIntOrNull()?.takeIf { it in 0..23 } ?: return null
    val minute = digits.substring(10, 12).toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val second = if (digits.length >= 14) digits.substring(12, 14).toIntOrNull()?.coerceIn(0, 59) ?: 0 else 0
    val rest = trimmed.substring(digits.length).trim()
    var offsetMinutes = 0
    if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
        val offsetDigits = rest.substring(1).filter(Char::isDigit)
        val offsetHours = offsetDigits.take(2).toIntOrNull()
        val offsetMins = offsetDigits.drop(2).take(2).toIntOrNull() ?: 0
        if (offsetHours != null) {
            offsetMinutes = (offsetHours * 60 + offsetMins) * if (rest[0] == '-') -1 else 1
        }
    }
    val epochDays = epgDaysFromCivil(year, month, day)
    val epochSeconds = epochDays * 86_400L + hour * 3_600L + minute * 60L + second - offsetMinutes * 60L
    return epochSeconds * 1000L
}

private fun epgDaysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yearOfEra = y - era * 400
    val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return era.toLong() * 146_097L + dayOfEra - 719_468L
}

private fun isXmlTagBoundary(char: Char?): Boolean =
    char == null || char == '>' || char == '/' || char.isWhitespace()

private fun readXmlAttribute(tag: String, name: String): String? {
    var from = 0
    while (true) {
        val index = tag.indexOf(name, from)
        if (index < 0) return null
        var cursor = index + name.length
        val before = tag.getOrNull(index - 1)
        if (before == null || !before.isWhitespace()) {
            from = cursor
            continue
        }
        while (cursor < tag.length && tag[cursor].isWhitespace()) cursor++
        if (tag.getOrNull(cursor) != '=') {
            from = index + name.length
            continue
        }
        cursor++
        while (cursor < tag.length && tag[cursor].isWhitespace()) cursor++
        val quote = tag.getOrNull(cursor)
        if (quote != '"' && quote != '\'') {
            from = cursor
            continue
        }
        val end = tag.indexOf(quote, cursor + 1)
        if (end < 0) return null
        return tag.substring(cursor + 1, end)
    }
}

private fun readXmlElementTexts(
    body: String,
    name: String,
    decodeEntities: (String) -> String,
    limit: Int = Int.MAX_VALUE,
): List<String> {
    val results = mutableListOf<String>()
    val open = "<$name"
    val close = "</$name>"
    var index = 0
    while (results.size < limit) {
        val start = body.indexOf(open, index)
        if (start < 0) break
        if (!isXmlTagBoundary(body.getOrNull(start + open.length))) {
            index = start + open.length
            continue
        }
        val tagEnd = body.indexOf('>', start)
        if (tagEnd < 0) break
        if (body[tagEnd - 1] == '/') {
            index = tagEnd + 1
            continue
        }
        val end = body.indexOf(close, tagEnd)
        if (end < 0) break
        val text = decodeXmlText(body.substring(tagEnd + 1, end), decodeEntities).trim()
        if (text.isNotEmpty()) results += text
        index = end + close.length
    }
    return results
}

private fun decodeXmlText(raw: String, decodeEntities: (String) -> String): String {
    if (!raw.contains("<![CDATA[")) return decodeEntities(raw)
    val builder = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
        val cdataStart = raw.indexOf("<![CDATA[", index)
        if (cdataStart < 0) {
            builder.append(decodeEntities(raw.substring(index)))
            break
        }
        builder.append(decodeEntities(raw.substring(index, cdataStart)))
        val contentStart = cdataStart + 9
        val cdataEnd = raw.indexOf("]]>", contentStart)
        if (cdataEnd < 0) {
            builder.append(raw.substring(contentStart))
            break
        }
        builder.appendRange(raw, contentStart, cdataEnd)
        index = cdataEnd + 3
    }
    return builder.toString()
}

/** Ordered scanner output before Kotlin merges aliases and finalizes programme times. */
fun xmltvRowsForParity(xml: String, start: Long, end: Long): List<String> = buildList {
    scanXmltvGuideKotlin(xml, start, end, ::decodeXmlEntitiesKotlin,
        onChannel = { id, names ->
            add("channel")
            add(id)
            add(names.size.toString())
            addAll(names)
        },
        onProgramme = { id, program ->
            add("programme")
            add(id)
            add(program.startMillis.toString())
            add(program.endMillis.toString())
            add(program.title)
            add(program.description.orEmpty())
            add(program.category.orEmpty())
        },
    )
}

private fun decodeXmlEntitiesKotlin(value: String): String {
    if ('&' !in value) return value
    val decoded = com.nuvio.app.features.livetv.xmltv.decodeXmlEntityUnits(value.map(Char::code))
    return CharArray(decoded.size) { decoded[it].toChar() }.concatToString()
}
