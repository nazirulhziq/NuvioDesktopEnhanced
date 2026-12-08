package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.xmltv.DesktopXmltvDecoder

internal actual fun decodeXmlEntitiesForPlatform(value: String): String =
    DesktopXmltvDecoder.decode(value)
