package ai.platon.pulsar.api.model

import ai.platon.pulsar.api.model.MergedDOMTreeNode
import ai.platon.pulsar.api.model.NodeType
import java.util.*

object CSSSelectorUtils {

    /**
     * Unescaped CSS identifier pattern: `-?[_A-Za-z][-_A-Za-z0-9]*`.
     *
     * Characters such as `:` and `.` are intentionally rejected: `#a:b` is parsed as a
     * pseudo-class and `#a.b` as "id=a and class=b", not as a single identifier.
     */
    private val CSS_IDENT_PATTERN = Regex("-?[_A-Za-z][-_A-Za-z0-9]*")

    /**
     * Check whether [s] can be used unescaped as a CSS identifier (class name, id, ...).
     */
    fun isValidCssIdent(s: String): Boolean = CSS_IDENT_PATTERN.matches(s)

    /**
     * Escape [value] for use as a CSS identifier, e.g. `product:delivery-service` becomes
     * `product\:delivery-service`.
     */
    fun escapeCssIdent(value: String): String {
        if (value.isEmpty()) {
            return value
        }
        if (value == "-") {
            return "\\-"
        }
        val sb = StringBuilder(value.length)
        value.forEachIndexed { i, c ->
            when {
                c == '\u0000' -> sb.append('\uFFFD')
                c.code in 1..0x1f || c.code == 0x7f -> sb.append('\\').append(c.code.toString(16)).append(' ')
                i == 0 && c.isDigit() -> sb.append('\\').append(c.code.toString(16)).append(' ')
                i == 1 && value[0] == '-' && c.isDigit() -> sb.append('\\').append(c.code.toString(16)).append(' ')
                c.isLetterOrDigit() || c == '_' || c == '-' -> sb.append(c)
                else -> sb.append('\\').append(c)
            }
        }
        return sb.toString()
    }

    /**
     * Escape [value] for use inside a double-quoted CSS attribute selector,
     * e.g. `div[id="..."]`.
     */
    fun escapeCssAttrValue(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\a ")
        .replace("\r", "\\d ")
        .replace("\u000C", "\\c ")

    /**
     * Build a best-effort CSS selector for this node.
     * Strategy:
     * - If an id exists, prefer #id (or tag[id="..."] if id is not a valid identifier)
     * - Else, use up to a few stable classes: tag.class1.class2
     * - Else, fall back to stable attributes like data-*, aria-label, name, type, role
     * - Else, return the lowercase tag name (or "*")
     */
    fun generateCSSSelector(node: MergedDOMTreeNode): String {
        // Only meaningful for elements
        if (node.nodeType != NodeType.ELEMENT_NODE) {
            return node.nodeName.lowercase(Locale.ROOT).ifBlank { "*" }
        }

        val tag = node.nodeName.lowercase(Locale.ROOT).ifBlank { "*" }
        val id = node.attributes["id"]?.trim()?.takeIf { it.isNotEmpty() }

        // Prefer id when present
        if (id != null) {
            return if (isValidCssIdent(id)) "#$id" else "$tag[id=\"${escapeCssAttrValue(id)}\"]"
        }

        // Then prefer valuable classes
        val cls = node.attributes["class"]?.trim().orEmpty()
        if (cls.isNotEmpty()) {
            val rawClasses = cls.split("\\s+".toRegex())
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            fun isLikelyStable(c: String): Boolean {
                // Filter out ugly, hashed or non-identifier classes heuristically
                if (c.length >= 40) return false
                if (!isValidCssIdent(c)) return false
                val letters = c.count { it.isLetter() }
                val digits = c.count { it.isDigit() }
                // Prefer those with letters and not purely digits; avoid overly random classes
                return letters >= 2
            }

            val stable = rawClasses.filter { isLikelyStable(it) }.take(3)
            if (stable.isNotEmpty()) {
                val classSel = stable.joinToString(separator = ".", prefix = ".") { it }
                return if (tag == "*") classSel else tag + classSel
            }
        }

        // Fallback to preferred attributes
        val preferredAttrs = listOf(
            "data-testid", "data-test", "data-cy", "data-selenium",
            "aria-label", "name", "type", "role", "title", "placeholder"
        )
        for (k in preferredAttrs) {
            val v = node.attributes[k]?.trim()?.takeIf { it.isNotEmpty() }
            if (v != null) {
                return "$tag[$k=\"${escapeCssAttrValue(v)}\"]"
            }
        }

        // Special-case input buttons with value
        if (tag == "input" || tag == "button") {
            val v = node.attributes["value"]?.trim()?.takeIf { it.isNotEmpty() }
            if (v != null) return "$tag[value=\"${escapeCssAttrValue(v)}\"]"
        }

        // Last resort: tag name
        return tag
    }
}
