package com.nuvio.app.features.livetv.xmltv

import com.nuvio.app.features.livetv.decodeXmlEntitiesForPlatform
import kotlin.random.Random
import kotlin.system.measureNanoTime

fun main(args: Array<String>) {
    if (args.singleOrNull() == "fallback") {
        val input = "Movie &#x1F600; &amp; news"
        check(decodeXmlEntitiesForPlatform(input) == "Movie 😀 & news")
        println("Kotlin fallback passed")
        return
    }

    val usual = listOf(
        "Evening News",
        "Salt &amp; Pepper",
        "Drama &quot;Part 2&quot;",
        "节目 &amp; أخبار 😀",
        "Episode 34: The Return",
        "Documentary: History &lt;Special Edition&gt;",
        "Sports & Results",
        "Evening bulletin with a look at today's headlines, weather and sport.",
    )
    val dense = listOf(
        "A & B ".repeat(40_000) + "&amp;",
        "A &amp; B &#x1F600; ".repeat(8192),
        "&invalid; &#xD800; Ａ".repeat(8192)
    )

    // Prove that the library was loaded and called, even when the app runs in shadow mode.
    decodeXmlEntitiesForPlatform("&amp;")
    val entry = DesktopXmltvDecoder::class.java.getDeclaredMethod("decodeNative", CharArray::class.java)
    entry.isAccessible = true
    var cases = 0
    fun confirm(value: String) {
        val expected = decodeXmlEntities(value)
        val result = (entry.invoke(null, value.toCharArray()) as CharArray).concatToString()
        check(result == expected) { "Native parity failed for case ${cases + 1}" }
        check(decodeXmlEntitiesForPlatform(value) == expected) { "App entry parity failed for case ${cases + 1}" }
        cases++
    }

    (usual + dense).forEach(::confirm)
    for (unit in Char.MIN_VALUE..Char.MAX_VALUE) {
        confirm("&#${unit}; &#x${unit};")
    }
    val random = Random(513)
    repeat(2_000) {
        confirm(buildString {
            repeat(random.nextInt(1, 20)) {
                append(random.nextInt(0x10000).toChar())
                append(usual[random.nextInt(usual.size)])
            }
        })
    }
    println("Kotlin and production JNI outputs matched for $cases inputs.")

    if (args.singleOrNull() != "benchmark") return

    fun speed(label: String, input: List<String>, calls: Int) {
        fun round(decode: (String) -> String): Long {
            var checksum = 0
            val elapsed = measureNanoTime {
                repeat(calls) { checksum += decode(input[it % input.size]).length }
            }
            check(checksum != 0)
            return elapsed / calls
        }
        val old = ::decodeXmlEntities
        val native = ::decodeXmlEntitiesForPlatform
        repeat(4) { round(old); round(native) }
        val oldRounds = mutableListOf<Long>()
        val newRounds = mutableListOf<Long>()
        repeat(7) { index ->
            if (index % 2 == 0) {
                oldRounds += round(old)
                newRounds += round(native)
            } else {
                newRounds += round(native)
                oldRounds += round(old)
            }
        }
        println("$label, median ns/string, Kotlin=${oldRounds.sorted()[3]}, Rust via app=${newRounds.sorted()[3]}")
    }

    speed("Titles and short descriptions", usual, 80_000)
    speed("Large and entity-heavy descriptions", dense, 40)
}
