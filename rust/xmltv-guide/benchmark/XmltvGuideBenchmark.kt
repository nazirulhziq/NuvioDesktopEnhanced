package com.nuvio.app.features.livetv

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.system.measureNanoTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

private val epoch = LocalDateTime.of(2026, 12, 10, 0, 0)
private val first = epoch.toInstant(ZoneOffset.UTC).toEpochMilli()
private val last = first + 51 * 3_600_000L

private fun buildGuide(channels: Int, slots: Int): String {
    val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss '+0000'")
    val times = (0..slots).map { epoch.plusHours(it.toLong()).format(format) }
    return buildString {
        appendLine("<tv>")
        repeat(channels) { channel ->
            appendLine("<channel id='channel-$channel.gb'><display-name>UK: Channel $channel (HD)</display-name></channel>")
        }
        repeat(channels) { channel ->
            repeat(slots) { index ->
                val title = if (index % 23 == 0) "News &amp; Sport &#x26BD;" else "News Broadcast $index"
                appendLine("<programme channel='channel-$channel.gb' start='${times[index]}' stop='${times[index + 1]}'><title>$title</title><desc>Guide description for this scheduled broadcast</desc><category>News</category></programme>")
            }
        }
        append("</tv>")
    }
}

private fun verify(file: File) {
    val tests = file.readLines().filter(String::isNotBlank).map { line ->
        val args = Json.parseToJsonElement(line).jsonObject.getValue("args").jsonArray
        Triple(args[0].jsonPrimitive.content, args[1].jsonPrimitive.long, args[2].jsonPrimitive.long)
    } + Triple(buildGuide(100, 100), first, last)
    for ((index, sample) in tests.withIndex()) {
        val (xml, start, end) = sample
        val expected = parseXmltvGuideKotlin(xml, start, end)
        val actual = DesktopXmltvGuideParser.parseWithRust(xml, start, end)
        check(actual == expected) { "Native schedule differs for fixture ${index + 1}" }
        check(parseXmltvGuide(xml, start, end) == expected)
    }
    val fallbacks = listOf(
        "<channel id='&#xD800;'/>",
        "<channel id='invalid\uD800utf16'/>",
    )
    for (xml in fallbacks) {
        check(DesktopXmltvGuideParser.parseWithRust(xml, first, last) == null)
        check(parseXmltvGuide(xml, first, last) == parseXmltvGuideKotlin(xml, first, last))
    }

    val duplicate = """
        <channel id="a.uk"><display-name>UK: World News (HD)</display-name></channel>
        <programme channel="A.UK" start="19700101000000"><title>First</title></programme>
        <programme channel="a.uk" start="19700101000000"><title>Duplicate</title></programme>
        <programme channel="a.uk" start="19700101003000"><title>Second</title></programme>
    """.trimIndent()
    val schedule = parseXmltvGuide(duplicate, 0, 3_600_000)
    check(schedule.epgKeysByName["worldnews"] == "a.uk")
    val programmes = schedule.programsByEpgKey.getValue("a.uk")
    check(programmes.map { it.title } == listOf("First", "Second"))
    check(programmes.map { it.endMillis } == listOf(1_800_000L, 5_400_000L))
    println("${tests.size} final guides, ${fallbacks.size} data fallbacks, and the alias/deduplication check passed.")
}

fun main(args: Array<String>) {
    when (args[0]) {
        "verify" -> verify(File(args[1]))
        "fallback" -> {
            val xml = buildGuide(2, 10)
            check(parseXmltvGuide(xml, first, last) == parseXmltvGuideKotlin(xml, first, last))
            println("Missing-library fallback passed.")
        }
        "benchmark" -> {
            val channels = args[1].toInt()
            val slots = args[2].toInt()
            val xml = buildGuide(channels, slots)
            val expected = minOf(slots, 52) * channels
            if (System.getProperty("nuvio.xmltv.guide.rust") == "on") {
                check(DesktopXmltvGuideParser.parseWithRust(xml, first, last)?.programsByEpgKey?.size == channels)
            }
            fun sample(): Long = measureNanoTime {
                val guide = parseXmltvGuide(xml, first, last)
                check(guide.programsByEpgKey.values.sumOf { it.size } == expected)
            }
            repeat(4) { sample() }
            val values = LongArray(7) { sample() }.apply { sort() }
            println("programmes=${channels * slots} retained=$expected chars=${xml.length} median_ms=${values[3] / 1_000_000.0}")
        }
    }
}
