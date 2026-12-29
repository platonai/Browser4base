package ai.platon.pulsar.ql.h2.udfs

import ai.platon.pulsar.ql.common.types.ValueDom
import org.jsoup.Jsoup
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@DisplayName("DomSelectFunctions UDF group")
class DomSelectFunctionsTest {

    private val doc = Jsoup.parse(
        """
        <html><body>
          <div id="root">
            <div class="item">
              <a href="/a" a-labels="nav">A</a>
              <a href="https://example.com/b">B</a>
              <img src="/img.png">
              <img src="https://example.com/i2.png">
              <p class="price">Price: 12.5 USD</p>
              <span class="num">42</span>
            </div>
          </div>
        </body></html>
        """.trimIndent(),
        "https://example.com/"
    )

    private val rootDom = ValueDom.get(doc.getElementById("root")!!)

    @Test
    @DisplayName("selectAll, selectFirst and selectNth work on static DOM")
    fun testSelectByCssQuery() {
        val selected = DomSelectFunctions.selectAll(rootDom, "a").list.map { it.string }
        assertEquals(2, selected.size)
        assertTrue(selected[0].contains("A"))
        assertTrue(selected[1].contains("B"))
        assertEquals("A", DomSelectFunctions.selectFirst(rootDom, "a").element.text())
        assertTrue(DomSelectFunctions.selectFirst(rootDom, ".missing").isNil)
        assertEquals("B", DomSelectFunctions.selectNth(rootDom, "a", 2).element.text())
        assertTrue(DomSelectFunctions.selectNth(rootDom, "a", 3).isNil)
        assertFailsWith<IndexOutOfBoundsException> { DomSelectFunctions.selectNth(rootDom, "a", 0) }
    }

    @Test
    @DisplayName("text extraction variants")
    fun testTextVariants() {
        assertEquals(listOf("A", "B"), DomSelectFunctions.allTexts(rootDom, "a").list.map { it.string })
        assertEquals("A", DomSelectFunctions.firstText(rootDom, "a"))
        assertEquals("B", DomSelectFunctions.nthText(rootDom, "a", 2))
        assertEquals("", DomSelectFunctions.firstText(rootDom, ".missing"))
        assertEquals("", DomSelectFunctions.nthText(rootDom, "a", 9))

        assertEquals(listOf("A", "B"), DomSelectFunctions.allOwnTexts(rootDom, "a").list.map { it.string })
        assertEquals("A", DomSelectFunctions.firstOwnText(rootDom, "a"))
        assertEquals("B", DomSelectFunctions.nthOwnText(rootDom, "a", 2))
        assertEquals("", DomSelectFunctions.nthOwnText(rootDom, "a", 9))

        assertEquals(listOf("A", "B"), DomSelectFunctions.wholeTexts(rootDom, "a").list.map { it.string })
        assertEquals("A", DomSelectFunctions.firstWholeText(rootDom, "a"))
        assertEquals("B", DomSelectFunctions.nthWholeText(rootDom, "a", 2))
    }

    @Test
    @DisplayName("html serialization variants")
    fun testHtmlVariants() {
        assertEquals(2, DomSelectFunctions.allSlimHtmls(rootDom, "a").list.size)
        assertTrue(DomSelectFunctions.firstSlimHtml(rootDom, "a").contains("A"))
        assertTrue(DomSelectFunctions.nthSlimHtml(rootDom, "a", 2).contains("B"))
        assertEquals(2, DomSelectFunctions.allMinimalHtmls(rootDom, "a").list.size)
        assertTrue(DomSelectFunctions.firstMinimalHtml(rootDom, "a").contains("A"))
        assertTrue(DomSelectFunctions.nthMinimalHtml(rootDom, "a", 2).contains("B"))
    }

    @Test
    @DisplayName("numeric extraction helpers")
    fun testNumericExtraction() {
        assertEquals(listOf("42"), DomSelectFunctions.allIntegers(rootDom, ".num").list.map { it.string })
        assertEquals(12, DomSelectFunctions.firstInteger(rootDom, ".price"))
        assertEquals(7, DomSelectFunctions.firstInteger(rootDom, ".missing", 7))
        assertEquals(-1, DomSelectFunctions.nthInteger(rootDom, "a", 2, -1))

        assertEquals(listOf(12.5f), DomSelectFunctions.allFloats(rootDom, ".price").list.map { it.float })
        assertEquals(12.5f, DomSelectFunctions.firstFloat(rootDom, ".price").float)
        assertEquals(3.5f, DomSelectFunctions.firstFloat(rootDom, ".missing", 3.5f).float)
        assertEquals(-1f, DomSelectFunctions.nthFloat(rootDom, "a", 2, -1f).float)
    }

    @Test
    @DisplayName("attribute and label extraction helpers")
    fun testAttributeExtraction() {
        assertEquals(
            listOf("/a", "https://example.com/b"),
            DomSelectFunctions.allAttrs(rootDom, "a", "href").list.map { it.string }
        )
        assertEquals("/a", DomSelectFunctions.firstAttr(rootDom, "a", "href"))
        assertEquals("https://example.com/b", DomSelectFunctions.nthAttr(rootDom, "a", 2, "href"))
        assertEquals("", DomSelectFunctions.firstAttr(rootDom, ".missing", "href"))

        val multiAttrs = DomSelectFunctions.allMultiAttrs(rootDom, "a", arrayOf("href", "a-labels"))
        assertEquals(2, multiAttrs.list.size)
        assertTrue(multiAttrs.list[0].string.contains("/a"))
        assertEquals(listOf("/a", "nav"), DomSelectFunctions.firstMultiAttrs(rootDom, "a", arrayOf("href", "a-labels")))
        assertEquals(
            listOf("https://example.com/b", ""),
            DomSelectFunctions.nthMultiAttrs(rootDom, "a", 2, arrayOf("href", "a-labels"))
        )
        assertEquals(listOf<String>(), DomSelectFunctions.firstMultiAttrs(rootDom, ".missing", arrayOf("href")))

        assertEquals(listOf("nav", ""), DomSelectFunctions.allNodesLabels(rootDom, "a").list.map { it.string })
        assertEquals("nav", DomSelectFunctions.firstNodeLabels(rootDom, "a"))
        assertEquals("", DomSelectFunctions.nthNodeLabels(rootDom, "a", 2))
    }

    @Test
    @DisplayName("image and href extraction helpers")
    fun testImageAndHrefExtraction() {
        assertEquals(
            listOf("https://example.com/img.png", "https://example.com/i2.png"),
            DomSelectFunctions.allImgs(rootDom, ".item").list.map { it.string }
        )
        assertEquals("https://example.com/img.png", DomSelectFunctions.firstImg(rootDom, ".item"))
        assertEquals("https://example.com/i2.png", DomSelectFunctions.nthImg(rootDom, ".item", 2))
        assertEquals("", DomSelectFunctions.nthImg(rootDom, ".item", 3))

        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            DomSelectFunctions.allHrefs(rootDom, ".item").list.map { it.string }
        )
        assertEquals("https://example.com/a", DomSelectFunctions.firstHref(rootDom, ".item"))
        assertEquals("https://example.com/b", DomSelectFunctions.nthHref(rootDom, ".item", 2))
        assertEquals("", DomSelectFunctions.nthHref(rootDom, ".item", 3))
    }

    @Test
    @DisplayName("regex extraction helpers")
    fun testRegexExtraction() {
        assertEquals(listOf("A", "B"), DomSelectFunctions.allRe1(rootDom, "a", "(\\w+)").list.map { it.string })
        assertEquals("A", DomSelectFunctions.firstRe1(rootDom, "a", "(\\w+)"))
        assertEquals("12", DomSelectFunctions.firstRe1(rootDom, ".price", "Price: (\\d+)", 1))
        assertEquals("5", DomSelectFunctions.firstRe1(rootDom, ".price", "Price: (\\d+)\\.(\\d+)", 2))

        val pair = DomSelectFunctions.firstRe2(rootDom, ".price", "(\\w+): (\\d+)")
        assertEquals(listOf("Price", "12"), pair.list.map { it.string })

        val customPair = DomSelectFunctions.firstRe2(rootDom, ".price", "Price: (\\d+)\\.(\\d+)", 1, 2)
        assertEquals(listOf("12", "5"), customPair.list.map { it.string })

        val allPairs = DomSelectFunctions.allRe2(rootDom, ".price", "(\\w+): (\\d+)")
        assertEquals(1, allPairs.list.size)
        assertTrue(allPairs.list[0].string.isNotBlank())

        val allCustomPairs = DomSelectFunctions.allRe2(rootDom, ".price", "Price: (\\d+)\\.(\\d+)", 1, 2)
        assertEquals(1, allCustomPairs.list.size)
        assertTrue(allCustomPairs.list[0].string.isNotBlank())
    }
}
