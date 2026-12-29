package ai.platon.pulsar.ql.h2

import ai.platon.pulsar.dom.FeaturedDocument
import ai.platon.pulsar.dom.nodes.GeoAnchor
import ai.platon.pulsar.ql.common.types.ValueDom
import org.jsoup.Jsoup
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisplayName("DomToH2Queries pure conversion helpers")
class DomToH2QueriesTest {

    private val doc = Jsoup.parse(
        """
        <html><body>
          <div id="root">
            <div class="item">
              <a href="/a">A</a>
              <a href="https://example.com/b?x=1">B</a>
              <img src="/img.png">
              <p class="price">Price: ${'$'}10</p>
            </div>
          </div>
        </body></html>
        """.trimIndent(),
        "https://example.com/"
    )

    private val rootElement = doc.getElementById("root")!!
    private val rootDom = ValueDom.get(rootElement)
    private val itemDom = ValueDom.get(doc.getElementsByClass("item").first()!!)

    @Test
    @DisplayName("select, selectFirstOrNull and selectNthOrNull transform elements")
    fun testSelectHelpers() {
        val anchors = DomToH2Queries.select(rootDom, "a") { it.text() }
        assertEquals(listOf("A", "B"), anchors.list.map { it.string })

        val filtered = DomToH2Queries.select(rootDom, "a") { if (it.text() == "B") null else it.text() }
        assertEquals(listOf("A"), filtered.list.map { it.string })

        assertEquals("Price: $10", DomToH2Queries.selectFirstOrNull(rootDom, "p.price") { it.text() })
        assertNull(DomToH2Queries.selectFirstOrNull(rootDom, "p.missing") { it.text() })

        assertEquals("B", DomToH2Queries.selectNthOrNull(rootDom, "a", 2) { it.text() })
        assertNull(DomToH2Queries.selectNthOrNull(rootDom, "a", 3) { it.text() })
    }

    @Test
    @DisplayName("getTexts, getLinks and getLinksIgnoreQuery extract texts and urls")
    fun testTextAndLinkExtraction() {
        assertEquals(listOf("A", "B"), DomToH2Queries.getTexts(rootElement, "a", 1, 10))
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b?x=1"),
            DomToH2Queries.getLinks(rootElement, "div.item", 1, 10)
        )
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            DomToH2Queries.getLinksIgnoreQuery(rootElement, "div.item", 1, 10)
        )
    }

    @Test
    @DisplayName("toValueArray converts elements into a ValueArray of ValueDom")
    fun testToValueArray() {
        val elements = doc.select("a")
        val array = DomToH2Queries.toValueArray(elements)
        assertEquals(2, array.list.size)
        assertEquals(listOf("A", "B"), array.list.map { (it as ValueDom).element.text() })
    }

    @Test
    @DisplayName("toResultSet builds column type based on column name")
    fun testToResultSet() {
        val domRs = DomToH2Queries.toResultSet("DOM", listOf(rootDom, itemDom))
        assertEquals("DOM", domRs.metaData.getColumnName(1))
        assertTrue(domRs.next())
        assertIs<ValueDom>(domRs.getObject(1))
        assertTrue(domRs.next())
        assertFalse(domRs.next())

        val textRs = DomToH2Queries.toResultSet("NAME", listOf("a", null))
        assertEquals("NAME", textRs.metaData.getColumnName(1))
        assertTrue(textRs.next())
        assertEquals("a", textRs.getString(1))
        assertTrue(textRs.next())
        assertEquals("", textRs.getString(1))
        assertFalse(textRs.next())
    }

    @Test
    @DisplayName("toDOMResultSet emits DOM and DOC columns for every element")
    fun testToDOMResultSet() {
        val featuredDocument = FeaturedDocument(doc, calculateFeatures = false)
        val rs = DomToH2Queries.toDOMResultSet(featuredDocument, listOf(itemDom))
        assertEquals(2, rs.metaData.columnCount)
        assertTrue(rs.next())
        assertIs<ValueDom>(rs.getObject("DOM"))
        assertIs<ValueDom>(rs.getObject("DOC"))
        assertFalse(rs.next())
    }

    @Test
    @DisplayName("toResultSet maps GeoAnchor rows to seven columns")
    fun testToResultSetFromAnchors() {
        val anchor = GeoAnchor(
            url = "https://example.com/1",
            text = "One",
            path = "div > a",
            left = 10,
            top = 20,
            width = 30,
            height = 40
        )
        val rs = DomToH2Queries.toResultSet(listOf(anchor))
        assertEquals(7, rs.metaData.columnCount)
        assertTrue(rs.next())
        assertEquals("https://example.com/1", rs.getString("URL"))
        assertEquals("One", rs.getString("TEXT"))
        assertEquals("div > a", rs.getString("PATH"))
        assertEquals("10", rs.getString("LEFT"))
        assertEquals("20", rs.getString("TOP"))
        assertEquals("30", rs.getString("WIDTH"))
        assertEquals("40", rs.getString("HEIGHT"))
        assertFalse(rs.next())
    }
}
