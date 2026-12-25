package ai.platon.pulsar.api.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class LocatorTest {

    @Test
    @DisplayName("CSS selectors containing ':' are not mistaken for a locator-type prefix")
    fun cssSelectorsWithColonStayCssPath() {
        listOf(
            "li:nth-child(2)",
            ".x\\:y",
            "#\\31 23numeric",
            "[id=\"a:b[1]/c 2\"]",
            ":root",
            "div > span.active:first-child",
            "button[data-testid=\"a:b\"]",
        ).forEach { selector ->
            val locator = Locator.parse(selector)
            assertEquals(Locator.Type.CSS_PATH, locator?.type, "type for $selector")
            assertEquals(selector, locator?.selector, "selector for $selector")
        }
    }

    @Test
    @DisplayName("known typed prefixes keep working")
    fun typedPrefixesStillParse() {
        assertEquals(Locator.Type.XPATH, Locator.parse("xpath://div[@id='x']")?.type)
        assertEquals("//div[@id='x']", Locator.parse("xpath://div[@id='x']")?.selector)

        val ref = Locator.parse("e15")
        assertEquals(Locator.Type.BACKEND_NODE_ID, ref?.type)
        assertEquals("15", ref?.selector)

        val backend = Locator.parse("backend:42")
        assertEquals(Locator.Type.BACKEND_NODE_ID, backend?.type)
        assertEquals("42", backend?.selector)

        val cssPrefixed = Locator.parse("css:li:nth-child(2)")
        assertEquals(Locator.Type.CSS_PATH, cssPrefixed?.type)
        assertEquals("li:nth-child(2)", cssPrefixed?.selector)
    }
}
