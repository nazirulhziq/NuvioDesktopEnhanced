package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.xmltv.decodeXmlEntities

internal actual fun decodeXmlEntitiesForPlatform(value: String): String = decodeXmlEntities(value)
