package ai.platon.pulsar.dom.select

import ai.platon.pulsar.dom.Documents
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PowerSelectorSafeSelectTest {

    @Test
    fun selectSafelySupportsPowerEqPseudoSelector() {
        val doc = Documents.parse(
            "<div id=\"product:delivery-service\">" +
                "<p class=\"a\">first</p><p class=\"a\">second</p></div>"
        )
        val els = doc.selectSafely("div[id=\"product:delivery-service\"] p:eq(1)")
        assertEquals(1, els.size)
        assertEquals("second", els[0].text())
    }

    @Test
    fun selectSafelySkipsInvalidBranchInCommaQuery() {
        val doc = Documents.parse("<div><p class=\"a\">first</p><p class=\"a\">second</p></div>")
        val els = doc.selectSafely("p:eq(1), div:invalidpseudo, p.a")
        assertEquals(2, els.size)
        assertEquals(listOf("first", "second"), els.map { it.text() })
    }

    @Test
    fun selectSafelySkipsInvalidBranchInQuotedCommaQuery() {
        val doc = Documents.parse("<div><p class=\"a\">first</p><p class=\"a\">second</p></div>")
        val els = doc.selectSafely("\"p:eq(1), div:invalidpseudo, p.a\"")
        assertEquals(2, els.size)
        assertEquals(listOf("first", "second"), els.map { it.text() })
    }

    @Test
    fun splitTopLevelQueriesHandlesApostropheInsideBarePseudoArgument() {
        val parts = PowerSelector.splitTopLevelQueries("p:contains(don't), div:invalidpseudo")
        assertEquals(2, parts.size)
        assertEquals("p:contains(don't)", parts[0].trim())
    }

    @Test
    fun selectSafelyReturnsEmptyForCompletelyInvalidQuery() {
        val doc = Documents.parse("<div><p>hello</p></div>")
        assertTrue(doc.selectSafely("div[[[").isEmpty())
        assertTrue(doc.selectSafely("   ").isEmpty())
        assertTrue(PowerSelector.selectSafely("p:unknown(", doc.document).isEmpty())
    }

    @Test
    fun splitTopLevelQueriesIgnoresCommasInsideArgumentsAndQuotes() {
        val parts = PowerSelector.splitTopLevelQueries(
            "div:contains(a,b), p[title=\"x,y\"], span:not(.a, .b)"
        )
        assertEquals(3, parts.size)
        assertEquals("div:contains(a,b)", parts[0].trim())
        assertEquals("p[title=\"x,y\"]", parts[1].trim())
        assertEquals("span:not(.a, .b)", parts[2].trim())
    }
}
