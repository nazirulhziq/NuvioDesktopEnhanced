package com.nuvio.app.features.livetv

internal fun parseXmltvGuide(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
): LiveTvEpgGuide = parseXmltvGuideForPlatform(xml, windowStartMillis, windowEndMillis)

internal fun parseXmltvGuideKotlin(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
): LiveTvEpgGuide {
    val result = XmltvGuideAccumulator(windowStartMillis)
    scanXmltvGuideKotlin(xml, windowStartMillis, windowEndMillis, ::decodeXmlEntities, result::addChannel, result::addProgramme)
    return result.finish()
}

internal fun decodeXmlEntities(value: String): String = decodeXmlEntitiesForPlatform(value)

internal expect fun parseXmltvGuideForPlatform(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
): LiveTvEpgGuide
