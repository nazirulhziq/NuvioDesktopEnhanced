package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class LiveTvEpgEntityTest {
    @Test
    fun knownNamedAndNumericEntitiesAreDecoded() {
        assertEquals(
            "News & <weather> \"today\" 'live' 😀!",
            decodeXmlEntities("News &amp; &lt;weather&gt; &quot;today&quot; &apos;live&apos; &#x1F600;&#33;"),
        )
    }

    @Test
    fun entityLengthBoundaryAndInvalidTextArePreserved() {
        assertEquals("! &#000000033; &unknown; &", decodeXmlEntities("&#00000033; &#000000033; &unknown; &"))
    }

    @Test
    fun longRunOfLiteralAmpersandsStillDecodesSubsequentEntities() {
        val literalText = "A & B ".repeat(40_000)
        assertEquals("$literalText&", decodeXmlEntities("$literalText&amp;"))
    }
}
