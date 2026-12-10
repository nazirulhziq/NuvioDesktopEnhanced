package com.nuvio.app.features.livetv

internal actual fun parseXmltvGuideForPlatform(
    xml: String,
    windowStartMillis: Long,
    windowEndMillis: Long,
): LiveTvEpgGuide = parseXmltvGuideKotlin(xml, windowStartMillis, windowEndMillis)
