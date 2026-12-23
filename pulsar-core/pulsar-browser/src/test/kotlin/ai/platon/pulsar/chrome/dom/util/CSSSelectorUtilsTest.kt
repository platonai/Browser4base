package ai.platon.pulsar.chrome.dom.util

import ai.platon.pulsar.api.model.MergedDOMTreeNode
import ai.platon.pulsar.api.model.NodeType
import ai.platon.pulsar.api.model.CSSSelectorUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class CSSSelectorUtilsTest {

    @Test
    @DisplayName("uses id when valid css identifier")
    fun usesIdWhenValidCssIdentifier() {
        val node = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("id" to "main")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("#main", sel)
    }

    @Test
    @DisplayName("uses attribute selector when id is not a valid css identifier and escapes")
    fun usesAttributeSelectorWhenIdIsNotAValidCssIdentifierAndEscapes() {
        val node = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("id" to "a\"b\\c")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        // Expect: div[id="a\"b\\c"]
        assertEquals("div[id=\"a\\\"b\\\\c\"]", sel)
    }

    @Test
    @DisplayName("uses up to three stable classes in order")
    fun usesUpToThreeStableClassesInOrder() {
        val node = MergedDOMTreeNode(
            nodeName = "div",
            attributes = mapOf(
                "class" to "btn  x__ y.. hashed-123 primary card"
            )
        )
        // Heuristics:
        // - "btn" -> letters >= 2? yes (b,t,n) => keep
        // - "x__" -> letters = 1 => drop
        // - "y.." -> contains '.' => drop
        // - "hashed-123" -> letters >= 2 => keep
        // - "primary" -> keep
        // - "card" -> would be 4th stable but we only take first 3
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("div.btn.hashed-123.primary", sel)
    }

    @Test
    @DisplayName("class selector without tag when tag is wildcard")
    fun classSelectorWithoutTagWhenTagIsWildcard() {
        val node = MergedDOMTreeNode(
            nodeName = "", // will become "*"
            attributes = mapOf("class" to "btn primary")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals(".btn.primary", sel)
    }

    @Test
    @DisplayName("falls back to preferred attributes")
    fun fallsBackToPreferredAttributes() {
        val node = MergedDOMTreeNode(
            nodeName = "SPAN",
            attributes = mapOf("aria-label" to "Close")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("span[aria-label=\"Close\"]", sel)
    }

    @Test
    @DisplayName("input prefers value attribute")
    fun inputPrefersValueAttribute() {
        val node = MergedDOMTreeNode(
            nodeName = "INPUT",
            attributes = mapOf("value" to "Search")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("input[value=\"Search\"]", sel)
    }

    @Test
    @DisplayName("last resort is lowercase tag")
    fun lastResortIsLowercaseTag() {
        val node = MergedDOMTreeNode(
            nodeName = "Section",
            attributes = emptyMap()
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("section", sel)
    }

    @Test
    @DisplayName("non-element returns name lowercased or star when blank")
    fun nonElementReturnsNameLowercasedOrStarWhenBlank() {
        val textWithName = MergedDOMTreeNode(
            nodeType = NodeType.TEXT_NODE,
            nodeName = "#TEXT",
            nodeValue = "hello"
        )
        assertEquals("#text", CSSSelectorUtils.generateCSSSelector(textWithName))

        val textBlankName = MergedDOMTreeNode(
            nodeType = NodeType.TEXT_NODE,
            nodeName = "",
            nodeValue = "hello"
        )
        assertEquals("*", CSSSelectorUtils.generateCSSSelector(textBlankName))
    }

    // New tests for tree scenarios

    @Test
    @DisplayName("selectors in a simple tree")
    fun selectorsInASimpleTree() {
        val li1 = MergedDOMTreeNode(
            nodeName = "LI",
            attributes = mapOf("class" to "item primary abcd1234"),
            children = listOf(
                MergedDOMTreeNode(nodeType = NodeType.TEXT_NODE, nodeName = "#text", nodeValue = "Home")
            )
        )
        val li2 = MergedDOMTreeNode(
            nodeName = "LI",
            attributes = mapOf("class" to "item secondary"),
            children = listOf(
                MergedDOMTreeNode(nodeType = NodeType.TEXT_NODE, nodeName = "#text", nodeValue = "About")
            )
        )
        val ul = MergedDOMTreeNode(
            nodeName = "UL",
            attributes = mapOf("class" to "menu main"),
            children = listOf(li1, li2)
        )
        val root = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("id" to "root"),
            children = listOf(ul)
        )

        // Root prefers id
        assertEquals("#root", CSSSelectorUtils.generateCSSSelector(root))
        // UL uses classes
        assertEquals("ul.menu.main", CSSSelectorUtils.generateCSSSelector(ul))
        // LI picks up to three stable classes (here two)
        assertEquals("li.item.primary.abcd1234", CSSSelectorUtils.generateCSSSelector(li1))
        assertEquals("li.item.secondary", CSSSelectorUtils.generateCSSSelector(li2))
    }

    @Test
    @DisplayName("deeply nested node selector remains based on itself")
    fun deeplyNestedNodeSelectorRemainsBasedOnItself() {
        val deepChild = MergedDOMTreeNode(
            nodeName = "SPAN",
            attributes = mapOf("aria-label" to "Badge")
        )
        val mid = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("class" to "container hashed__999"),
            children = listOf(deepChild)
        )
        val root = MergedDOMTreeNode(
            nodeName = "SECTION",
            attributes = mapOf("id" to "profile"),
            children = listOf(mid)
        )
        // Even within a tree, selector uses node's own traits only
        assertEquals("#profile", CSSSelectorUtils.generateCSSSelector(root))
        // Heuristic keeps both stable classes
        assertEquals("div.container.hashed__999", CSSSelectorUtils.generateCSSSelector(mid))
        assertEquals("span[aria-label=\"Badge\"]", CSSSelectorUtils.generateCSSSelector(deepChild))
    }

    @Test
    @DisplayName("shadow root descendants are handled as regular nodes for selector")
    fun shadowRootDescendantsAreHandledAsRegularNodesForSelector() {
        val insideShadow = MergedDOMTreeNode(
            nodeName = "INPUT",
            attributes = mapOf("id" to "a b", "value" to "Ignored because id present")
        )
        val host = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("class" to "host"),
            shadowRoots = listOf(
                MergedDOMTreeNode(nodeName = "#SHADOW-ROOT", children = listOf(insideShadow))
            )
        )
        // Host uses classes
        assertEquals("div.host", CSSSelectorUtils.generateCSSSelector(host))
        // Inside shadow uses attribute selector for non-identifier id
        assertEquals("input[id=\"a b\"]", CSSSelectorUtils.generateCSSSelector(insideShadow))
    }

    @Test
    @DisplayName("wildcard tag in tree yields class-only selector")
    fun wildcardTagInTreeYieldsClassOnlySelector() {
        val child = MergedDOMTreeNode(
            nodeName = "",
            attributes = mapOf("class" to "chip primary")
        )
        val parent = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("class" to "container"),
            children = listOf(child)
        )
        // Parent uses classes
        assertEquals("div.container", CSSSelectorUtils.generateCSSSelector(parent))
        // Child has wildcard tag -> class-only
        assertEquals(".chip.primary", CSSSelectorUtils.generateCSSSelector(child))
    }

    @Test
    @DisplayName("id containing colon falls back to a valid attribute selector")
    fun idContainingColonFallsBackToAttributeSelector() {
        val node = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("id" to "product:delivery-service")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("div[id=\"product:delivery-service\"]", sel)

        val doc = org.jsoup.Jsoup.parse("<div id=\"product:delivery-service\"></div>")
        assertEquals(1, doc.select(sel).size)
    }

    @Test
    @DisplayName("id containing dot falls back to attribute selector instead of silent mismatch")
    fun idContainingDotFallsBackToAttributeSelector() {
        val node = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("id" to "a.b")
        )
        val sel = CSSSelectorUtils.generateCSSSelector(node)
        assertEquals("div[id=\"a.b\"]", sel)

        val doc = org.jsoup.Jsoup.parse("<div id=\"a.b\"></div><div id=\"a\" class=\"b\"></div>")
        val matched = doc.select(sel)
        assertEquals(1, matched.size)
        assertEquals("a.b", matched[0].id())
    }

    @Test
    @DisplayName("css identifier validation rejects colon and dot")
    fun cssIdentifierValidationRejectsColonAndDot() {
        assertEquals(true, CSSSelectorUtils.isValidCssIdent("main"))
        assertEquals(true, CSSSelectorUtils.isValidCssIdent("a_b-1"))
        assertEquals(false, CSSSelectorUtils.isValidCssIdent("product:delivery-service"))
        assertEquals(false, CSSSelectorUtils.isValidCssIdent("a.b"))
        assertEquals(false, CSSSelectorUtils.isValidCssIdent("1abc"))
    }

    @Test
    @DisplayName("escapeCssIdent escapes punctuation and leading digits")
    fun escapeCssIdentEscapesSpecialCharacters() {
        assertEquals("product\\:delivery-service", CSSSelectorUtils.escapeCssIdent("product:delivery-service"))
        assertEquals("a\\.b", CSSSelectorUtils.escapeCssIdent("a.b"))
        assertEquals("a\\ b", CSSSelectorUtils.escapeCssIdent("a b"))
        assertEquals("\\31 abc", CSSSelectorUtils.escapeCssIdent("1abc"))
        assertEquals("\\-", CSSSelectorUtils.escapeCssIdent("-"))
    }

    @Test
    @DisplayName("escapeCssAttrValue escapes quotes, backslashes and newlines")
    fun escapeCssAttrValueEscapesQuotesBackslashesAndNewlines() {
        assertEquals("a\\\"b\\\\c", CSSSelectorUtils.escapeCssAttrValue("a\"b\\c"))
        assertEquals("a\\a b", CSSSelectorUtils.escapeCssAttrValue("a\nb"))
    }

    @Test
    @DisplayName("class names that are not valid css identifiers are filtered out")
    fun invalidClassNamesAreFilteredOut() {
        val node = MergedDOMTreeNode(
            nodeName = "DIV",
            attributes = mapOf("class" to "2col primary a:b")
        )
        assertEquals("div.primary", CSSSelectorUtils.generateCSSSelector(node))
    }
}
