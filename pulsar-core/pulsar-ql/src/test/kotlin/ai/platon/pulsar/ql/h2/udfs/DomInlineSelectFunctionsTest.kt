package ai.platon.pulsar.ql.h2.udfs

import ai.platon.pulsar.ql.common.types.ValueDom
import org.jsoup.Jsoup
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test
import kotlin.test.assertEquals

@DisplayName("DomInlineSelectFunctions UDF group")
class DomInlineSelectFunctionsTest {

    private val doc = Jsoup.parse(
        "<html><body><div id='root'><a href='/a'>A</a><a href='/b'>B</a><a href='/c'>C</a></div></body></html>",
        "https://example.com/"
    )

    private val rootDom = ValueDom.get(doc.getElementById("root")!!)

    @Test
    @DisplayName("inlineSelect returns matching elements as ValueDom array")
    fun testInlineSelect() {
        val all = DomInlineSelectFunctions.inlineSelect(rootDom, "a")
        assertEquals(listOf("A", "B", "C"), all.list.map { (it as ValueDom).element.text() })

        val sliced = DomInlineSelectFunctions.inlineSelect(rootDom, "a", 2, 1)
        assertEquals(listOf("B"), sliced.list.map { (it as ValueDom).element.text() })
    }

    @Test
    @DisplayName("inlineSelectText returns matching element texts")
    fun testInlineSelectText() {
        val all = DomInlineSelectFunctions.inlineSelectText(rootDom, "a")
        assertEquals(listOf("A", "B", "C"), all.list.map { it.string })

        val sliced = DomInlineSelectFunctions.inlineSelectText(rootDom, "a", 2, 1)
        assertEquals(listOf("B"), sliced.list.map { it.string })
    }
}
