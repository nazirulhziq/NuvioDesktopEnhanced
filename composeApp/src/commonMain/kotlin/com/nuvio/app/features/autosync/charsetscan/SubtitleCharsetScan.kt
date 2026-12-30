package com.nuvio.app.features.autosync

import kotlin.math.min

private const val MAX_SAMPLE_BYTES = 4096

internal data class SubtitleCharsetSample(
    val offset: Int,
    val length: Int,
    val asciiLetters: Int,
    val nonAscii: Int,
    val longestNonAsciiRun: Int,
    val hiragana: Int,
    val big5Trails: Int,
    val thai: Int,
    val hebrew: Int,
    val arabic: Int,
    val russian: Int,
    val koi8: Int,
    val greek: Int,
    val c0ToDf: Int,
    val turkish: Int,
    val centralEuropean: Int,
    val vietnamese: Int,
)

internal fun sampleSubtitleCharsetKotlin(bytes: ByteArray, offset: Int, length: Int): SubtitleCharsetSample {
    val end = offset + length
    var firstHigh = offset
    while (firstHigh < end && bytes[firstHigh] >= 0) firstHigh++
    val start = if (firstHigh < end) maxOf(offset, firstHigh - 100) else end
    val sampleLength = min(end - start, MAX_SAMPLE_BYTES)
    val sampleEnd = start + sampleLength
    var ascii = 0
    var nonAscii = 0
    var run = 0
    var longest = 0
    var hiragana = 0
    var big5 = 0
    var nextSjis = start
    var nextBig5 = start
    var thai = 0
    var hebrew = 0
    var arabic = 0
    var russian = 0
    var koi8 = 0
    var greek = 0
    var c0ToDf = 0
    var turkish = 0
    var centralEuropean = 0
    var vietnamese = 0

    for (index in start until sampleEnd) {
        val byte = bytes[index].toInt() and 0xff
        val next = if (index + 1 < sampleEnd) bytes[index + 1].toInt() and 0xff else -1
        if (byte in 65..90 || byte in 97..122) ascii++
        if (byte >= 0x80) {
            nonAscii++
            run++
            longest = maxOf(longest, run)
        } else {
            run = 0
        }
        if (index >= nextSjis && byte == 0x82 && next in 0x9f..0xf1) {
            hiragana++
            nextSjis = index + 2
        }
        if (index >= nextBig5 && byte in 0xa1..0xf9 && next in 0x40..0x7e) {
            big5++
            nextBig5 = index + 2
        }
        if (byte in 0xa1..0xbf) thai++
        if (byte in 0xe0..0xfa) hebrew++
        if (byte in 0xc0..0xdf) c0ToDf++
        if (byte == 0xc7 && next == 0xe1) arabic++
        when (byte) {
            0xee, 0xe0, 0xe5, 0xe8, 0xff, 0xfb, 0xf3, 0xfd, 0xfe -> russian++
            0xcf, 0xc1, 0xc5, 0xc9, 0xd5, 0xdf -> koi8++
        }
        when (byte) {
            0xe1, 0xef, 0xe5, 0xe7, 0xfd, 0xfe, 0xe9, 0xf5, 0xf9, 0xdc, 0xdd, 0xde, 0xdf, 0xfa, 0xfb, 0xfc -> greek++
        }
        when (byte) {
            0xf0, 0xfe, 0xfd, 0xd0, 0xde, 0xdd -> turkish++
            0xb9, 0xb3, 0x9c, 0x9f, 0x9a, 0x9e, 0x8c, 0x8f, 0x8a, 0x8e, 0x8d, 0x9d, 0xcf, 0xef, 0xbe -> centralEuropean++
            0xcc, 0xd2, 0xf2, 0xf5 -> vietnamese++
        }
    }
    return SubtitleCharsetSample(
        start, sampleLength, ascii, nonAscii, longest, hiragana, big5, thai, hebrew, arabic,
        russian, koi8, greek, c0ToDf, turkish, centralEuropean, vietnamese,
    )
}

@OptIn(ExperimentalStdlibApi::class)
fun subtitleCharsetScanForParity(raw: String, mode: String): List<Int> {
    val bytes = runCatching { raw.hexToByteArray() }.getOrNull() ?: return emptyList()
    return when (mode) {
        "utf8" -> listOf(if (isFastValidUtf8Kotlin(bytes, 0, bytes.size)) 1 else 0)
        "koi8" -> listOf(if (hasKoi8VowelsKotlin(bytes, 0, bytes.size)) 1 else 0)
        "sample" -> with(sampleSubtitleCharsetKotlin(bytes, 0, bytes.size)) {
            listOf(
                offset, length, asciiLetters, nonAscii, longestNonAsciiRun, hiragana, big5Trails,
                thai, hebrew, arabic, russian, koi8, greek, c0ToDf, turkish, centralEuropean, vietnamese,
            )
        }
        else -> emptyList()
    }
}
internal fun hasKoi8VowelsKotlin(bytes: ByteArray, offset: Int, length: Int): Boolean {
    val sampleLength = min(length, MAX_SAMPLE_BYTES)
    val end = offset + sampleLength
    var russianVowels = 0
    var koi8Vowels = 0
    for (i in offset until end) {
        val b = bytes[i].toInt() and 0xFF
        if (b == 0xEE || b == 0xE0 || b == 0xE5 || b == 0xE8 || b == 0xFF || b == 0xFB) russianVowels++
        if (b == 0xCF || b == 0xC1 || b == 0xC5 || b == 0xC9 || b == 0xD5 || b == 0xDF) koi8Vowels++
    }
    return koi8Vowels > russianVowels && koi8Vowels >= 3
}

internal fun isFastValidUtf8Kotlin(bytes: ByteArray, offset: Int, length: Int): Boolean {
    var i = offset
    val end = offset + length
    while (i < end) {
        val b1 = bytes[i++].toInt() and 0xFF
        if (b1 <= 0x7F) continue
        if (b1 in 0xC2..0xDF) {
            if (i >= end || (bytes[i++].toInt() and 0xC0) != 0x80) return false
        } else if (b1 in 0xE0..0xEF) {
            if (i + 1 >= end || (bytes[i++].toInt() and 0xC0) != 0x80 || (bytes[i++].toInt() and 0xC0) != 0x80) return false
        } else if (b1 in 0xF0..0xF4) {
            if (i + 2 >= end || (bytes[i++].toInt() and 0xC0) != 0x80 || (bytes[i++].toInt() and 0xC0) != 0x80 || (bytes[i++].toInt() and 0xC0) != 0x80) return false
        } else {
            return false
        }
    }
    return true
}
