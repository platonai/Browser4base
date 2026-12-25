package ai.platon.pulsar.ql.h2.udfs

import ai.platon.pulsar.dom.FeaturedDocument
import ai.platon.pulsar.dom.select.PowerSelector
import ai.platon.pulsar.ql.h2.DomToH2Queries
import ai.platon.pulsar.ql.h2.domValue
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Colon pseudo-classes and CSS-escaped id/class selectors must resolve the same
 * way through every selection engine X-SQL exposes:
 *
 * - the standard Jsoup engine (reference CSS semantics),
 * - PowerCSS (`PowerSelector`),
 * - the `DOM_FIRST_TEXT` / `DOM_SELECT_FIRST` / `DOM_NTH_TEXT` scalar UDFs, and
 * - `FeaturedDocument.select`, which is the selection path used by the
 *   `DOM_LOAD_AND_SELECT` / `DOM_LOAD_ALL_AND_SELECT` table UDFs.
 */
class PowerCssXSqlConsistencyTest {

    private val html = """
        <html><body>
          <ul id="letters">
            <li>Alpha</li>
            <li>Beta</li>
            <li>Gamma</li>
          </ul>
          <div id="cards">
            <div class="card"><span class="name">Card 1</span><button class="buy">Buy 1</button></div>
            <div class="card"><span class="name">Card 2</span><button class="buy">Buy 2</button></div>
            <div class="card"><span class="name">Card 3</span><button class="buy">Buy 3</button></div>
          </div>
          <div id="123numeric">Numeric id</div>
          <div id="a:b[1]/c 2">Weird id</div>
          <div id="a b">Space id</div>
          <div class="x:y">Colon class</div>
          <div class="disabled:opacity-50">Tailwind class</div>
          <div class="price">$19.99</div>
        </body></html>
    """.trimIndent()

    private val doc = Jsoup.parse(html)
    private val featured = FeaturedDocument(doc, calculateFeatures = false)
    private val xsqlDom = domValue(doc)

    /** Selectors the stock Jsoup parser also understands; all engines must agree. */
    private val semanticCases = listOf(
        "li:nth-child(2)" to "Beta",
        "#letters > li:nth-of-type(3)" to "Gamma",
        "[id=\"a:b[1]/c 2\"]" to "Weird id",
        ".price" to "\$19.99"
    )

    /**
     * CSS escape syntax Jsoup's parser rejects; PowerCSS and every X-SQL
     * selection path must still resolve them consistently.
     */
    private val escapedCases = listOf(
        ".x\\:y" to "Colon class",
        ".disabled\\:opacity-50" to "Tailwind class",
        "#\\31 23numeric" to "Numeric id",
        "#a\\ b" to "Space id"
    )

    private val multiTextCases = listOf(
        "#cards > .card > .buy" to listOf("Buy 1", "Buy 2", "Buy 3"),
        "li:nth-child(odd)" to listOf("Alpha", "Gamma"),
        ".card:nth-of-type(2) .name" to listOf("Card 2")
    )

    @Test
    @DisplayName("DOM_FIRST_TEXT agrees with Jsoup and PowerCSS for colon pseudo/attribute selectors")
    fun firstTextAgreesAcrossEngines() {
        semanticCases.forEach { (selector, expected) ->
            val jsoupText = doc.selectFirst(selector)?.text()
            val powerText = PowerSelector.selectFirst(selector, doc)?.text()
            val xsqlText = DomSelectFunctions.firstText(xsqlDom, selector)
            val xsqlSelected = DomSelectFunctions.selectFirst(xsqlDom, selector).element.text()
            val featuredText = featured.selectFirstOrNull(selector)?.text()

            assertEquals(expected, jsoupText, "Jsoup reference failed for `$selector`")
            assertEquals(expected, powerText, "PowerCSS failed for `$selector`")
            assertEquals(expected, xsqlText, "DOM_FIRST_TEXT failed for `$selector`")
            assertEquals(expected, xsqlSelected, "DOM_SELECT_FIRST failed for `$selector`")
            assertEquals(expected, featuredText, "FeaturedDocument.selectFirstOrNull failed for `$selector`")
        }
    }

    @Test
    @DisplayName("DOM_FIRST_TEXT and PowerCSS agree on CSS-escaped id/class selectors")
    fun escapedFirstTextAgreesAcrossPowerCssAndXsql() {
        escapedCases.forEach { (selector, expected) ->
            val powerText = PowerSelector.selectFirst(selector, doc)?.text()
            val xsqlText = DomSelectFunctions.firstText(xsqlDom, selector)
            val xsqlSelected = DomSelectFunctions.selectFirst(xsqlDom, selector).element.text()
            val featuredText = featured.selectFirstOrNull(selector)?.text()

            assertEquals(expected, powerText, "PowerCSS failed for `$selector`")
            assertEquals(expected, xsqlText, "DOM_FIRST_TEXT failed for `$selector`")
            assertEquals(expected, xsqlSelected, "DOM_SELECT_FIRST failed for `$selector`")
            assertEquals(expected, featuredText, "FeaturedDocument.selectFirstOrNull failed for `$selector`")
        }
    }

    @Test
    @DisplayName("DOM_LOAD_AND_SELECT selection path agrees with Jsoup for colon and escaped selectors")
    fun loadAndSelectSelectionAgreesAcrossEngines() {
        multiTextCases.forEach { (selector, expected) ->
            val jsoupTexts = doc.select(selector).map { it.text() }
            val powerTexts = PowerSelector.select(selector, doc).map { it.text() }
            val loadAndSelectTexts = featured.select(selector).map { it.text() }
            val xsqlTexts = DomToH2Queries.select(xsqlDom, selector) { it.text() }
                .list.map { it.string }

            assertEquals(expected, jsoupTexts, "Jsoup reference failed for `$selector`")
            assertEquals(expected, powerTexts, "PowerCSS failed for `$selector`")
            assertEquals(expected, loadAndSelectTexts, "load_and_select path failed for `$selector`")
            assertEquals(expected, xsqlTexts, "DOM_ALL_TEXTS failed for `$selector`")
        }
    }

    @Test
    @DisplayName("offset/limit selection and DOM_NTH_TEXT agree across engines")
    fun offsetLimitAndNthAgreeAcrossEngines() {
        val selector = "#cards > .card > .buy"
        val expected = doc.select(selector).map { it.text() }

        val loadAndSelectPage = featured.select(selector, 2, 1).map { it.text() }
        val nthText = DomSelectFunctions.nthText(xsqlDom, selector, 2)
        val nthTextFromJsoup = DomToH2Queries.selectNthOrNull(xsqlDom, selector, 2) { it.text() }

        assertEquals(expected.drop(1).take(1), loadAndSelectPage)
        assertEquals(expected[1], nthText)
        assertEquals(expected[1], nthTextFromJsoup)
    }

    @Test
    @DisplayName("malformed selectors return no matches instead of crashing X-SQL UDFs")
    fun malformedSelectorIsEmptyInPowerCssAndXsql() {
        val bad = "div[&bad"
        assertEquals("", DomSelectFunctions.firstText(xsqlDom, bad))
        assertEquals(true, DomSelectFunctions.selectAll(xsqlDom, bad).list.isEmpty())
        assertEquals(emptyList<String>(), featured.select(bad).map { it.text() })
    }
}
