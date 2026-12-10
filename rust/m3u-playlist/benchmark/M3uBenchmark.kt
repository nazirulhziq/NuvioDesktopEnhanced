package com.nuvio.app.features.livetv

import java.io.File
import kotlin.system.measureNanoTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private fun playlist(size: Int): String = buildString {
    appendLine("#EXTM3U")
    repeat(size) { index ->
        appendLine("#EXTINF:-1 tvg-id=\"ch-$index\" tvg-logo=\"https://media.example/icon.png\" group-title=\"News, TV\",Channel $index")
        if (index % 4 == 0) appendLine("#EXTVLCOPT:http-user-agent=Station/1.0")
        if (index % 4 == 1) appendLine("#KODIPROP:inputstream.adaptive.manifest_type=hls")
        if (index % 4 == 2) appendLine("#EXTHTTP:{\"Referer\":\"https://media.example/\"}")
        appendLine("https://video.example/live/$index.m3u8|Origin=https://media.example")
    }
}

private fun verify(file: File) {
    val source = LiveTvPlaylist("sample", "Fixture playlist", LiveTvPlaylistType.LocalFile, "")
    val fixtures = file.readLines().filter(String::isNotBlank).map {
        Json.parseToJsonElement(it).jsonObject.getValue("args").jsonArray.single().jsonPrimitive.content
    } + playlist(10_000)

    fixtures.forEachIndexed { index, payload ->
        val expected = parseM3uPlaylistKotlin(payload, source)
        val native = checkNotNull(DesktopM3uParser.parseWithRust(payload, source)) { "Rust declined fixture ${index + 1}" }
        check(native == expected) { "Native M3U results differ for fixture ${index + 1}" }
        check(native.zip(expected).all { (actual, original) ->
            actual.headers.entries.toList() == original.headers.entries.toList()
        }) { "Native M3U header order differs for fixture ${index + 1}" }
        check(parseM3uPlaylist(payload, source) == expected)
    }

    val fallback = listOf(
        "#EXTHTTP:{Referer:example}\nhttps://video.example/stream",
        "#EXTHTTP:{\"X-Number\":42}\nhttps://video.example/stream",
        "https://video.example/stream|Referer=%ZZ",
        "https://video.example/stream|X-Café=1&X-CAFÉ=2",
        "#EXTİNF:-1,Case folded\nhttps://video.example/stream",
        "#EXTINF:-1,Invalid UTF-16 \uD800\nhttps://video.example/stream",
    )
    for (payload in fallback) {
        check(DesktopM3uParser.parseWithRust(payload, source) == null)
        check(parseM3uPlaylist(payload, source) == parseM3uPlaylistKotlin(payload, source))
    }
    println("${fixtures.size} native playlist comparisons and ${fallback.size} Kotlin fallbacks passed.")
}

fun main(args: Array<String>) {
    when (args[0]) {
        "verify" -> verify(File(args[1]))
        "fallback" -> {
            val payload = playlist(12)
            check(parseM3uPlaylist(payload) == parseM3uPlaylistKotlin(payload))
            println("Missing-library fallback passed.")
        }
        "benchmark" -> {
            val size = args[1].toInt()
            val payload = playlist(size)
            if (System.getProperty("nuvio.m3u.rust") == "on") {
                check(DesktopM3uParser.parseWithRust(payload, null)?.size == size)
            }
            fun run(): Long = measureNanoTime {
                val channels = parseM3uPlaylist(payload)
                check(channels.size == size && channels.last().name == "Channel ${size - 1}")
            }
            repeat(5) { run() }
            val elapsed = LongArray(9) { run() }
            elapsed.sort()
            println("channels=$size bytes=${payload.length} median_ms=${elapsed[4] / 1_000_000.0}")
        }
    }
}
