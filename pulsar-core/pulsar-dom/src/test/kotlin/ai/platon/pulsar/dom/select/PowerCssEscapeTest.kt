package ai.platon.pulsar.dom.select

import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PowerCssEscapeTest {

    private val doc = Jsoup.parse(
        """
        <html><body>
          <div id="123numeric">num</div>
          <div id="a:b[1]/c 2">weird</div>
          <div class="x:y">colon</div>
          <div class="disabled:opacity-50">tailwind</div>
          <div class="x">plain</div>
          <div id="a b">space</div>
        </body></html>
        """.trimIndent()
    )

    @Test
    @DisplayName("CSS hex escapes in ids match the decoded id value")
    fun hexEscapedIdResolves() {
        assertEquals("num", PowerSelector.selectFirst("#\\31 23numeric", doc)?.text())
        assertEquals("weird", PowerSelector.selectFirst("[id=\"a:b[1]/c 2\"]", doc)?.text())
        // CSS.escape encodes a space as `\ ` (not a hex escape); it must stay a space.
        assertEquals("space", PowerSelector.selectFirst("#a\\ b", doc)?.text())
    }

    @Test
    @DisplayName("CSS escapes in class names match the real class token")
    fun escapedClassNamesResolve() {
        assertEquals("colon", PowerSelector.selectFirst(".x\\:y", doc)?.text())
        assertEquals("tailwind", PowerSelector.selectFirst(".disabled\\:opacity-50", doc)?.text())
        assertEquals("plain", PowerSelector.selectFirst(".x", doc)?.text())
        assertNull(PowerSelector.selectFirst(".missing\\:class", doc))
    }

    @Test
    @DisplayName("malformed selectors are still rejected by the parser")
    fun malformedSelectorsRejected() {
        assertThrows<PowerSelectorParseException> {
            PowerQueryParser.parse("div.[&_svg]")
        }
    }
}
