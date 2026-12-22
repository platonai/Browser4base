package ai.platon.pulsar.dom.select

import ai.platon.pulsar.common.urls.Hyperlink
import ai.platon.pulsar.common.urls.URLUtils
import ai.platon.pulsar.dom.nodes.GeoAnchor
import ai.platon.pulsar.dom.nodes.TraverseState
import ai.platon.pulsar.dom.nodes.node.ext.cleanText
import ai.platon.pulsar.dom.nodes.node.ext.rectangle
import ai.platon.pulsar.dom.nodes.node.ext.sequence
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.select.Elements
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeTraversor
import java.util.*
import kotlin.NoSuchElementException

/**
 * In-box syntax, cases:
 * <ul>
 *   <li>div:in-box(200, 200, 300, 300)</li>
 *   <li>div:in-box(200, 200, 300, 300, 50)</li>
 *   <li>*:in-box(200, 200, 300, 300)</li>
 *   <li>*:in-box(200, 200, 300, 300, 50)</li>
 *   <li>div:in-box(200, 200, 300, 300),*:in-box(200, 200, 300, 300, 50)</li>
 * </ul>
 *
 * Simplified in-box syntax version:
 * <ul>
 *   <li>200x300</li>
 *   <li>200x300,300x500</li>
 * </ul>
 * */
@JvmField val BOX_CSS_PATTERN_1 = Regex(".{1,5}:in-box\\(\\d+(,\\d+\\){1,4})")
@JvmField val BOX_CSS_PATTERN = Regex("$BOX_CSS_PATTERN_1(,$BOX_CSS_PATTERN_1)?")

@JvmField val BOX_SYNTAX_PATTERN_1 = Regex("(\\d+)[xX](\\d+)")
@JvmField val BOX_SYNTAX_PATTERN = Regex("$BOX_SYNTAX_PATTERN_1(\\s*,\\s*$BOX_SYNTAX_PATTERN_1)?")

/**
 * Convert a box query to a normal css query
 */
fun convertCssQuery(cssQuery: String): String {
    val matcher = BOX_SYNTAX_PATTERN.toPattern().matcher(cssQuery)
    if (matcher.find()) {
        return cssQuery.split(",")
            .map { it.split('x', 'X') }
            .joinToString { "*:in-box(${it[0]}, ${it[1]})" }
    }

    // Bad syntax, no element should find
    return cssQuery
}

inline fun Node.collectIf(crossinline filter: (Node) -> Boolean): List<Node> {
    return collectIfTo(mutableListOf(), filter)
}

inline fun <C : MutableCollection<Node>> Node.collectIfTo(destination: C, crossinline filter: (Node) -> Boolean): C {
    NodeTraversor.traverse({ node, _-> if (filter(node)) { destination.add(node) } }, this)
    return destination
}

inline fun <O> Node.collect(crossinline transform: (Node) -> O?): List<O?> {
    val destination = mutableListOf<O?>()
    NodeTraversor.traverse({ node, _-> destination.add(transform(node)) }, this)
    return destination
}

inline fun <O> Node.collectNotNull(crossinline transform: (Node) -> O?): List<O> {
    return collectNotNullTo(mutableListOf(), transform)
}

inline fun <O, C : MutableCollection<O?>> Node.collectTo(destination: C, crossinline transform: (Node) -> O?): C {
    NodeTraversor.traverse({ node, _-> destination.add(transform(node)) }, this)
    return destination
}

inline fun <O, C : MutableCollection<O>> Node.collectNotNullTo(destination: C, crossinline transform: (Node) -> O?): C {
    NodeTraversor.traverse({ node, _-> transform(node)?.also { destination.add(it) } }, this)
    return destination
}

inline fun Node.filter(crossinline predicate: (Node) -> TraverseState): List<Node> {
    return filterTo(mutableListOf(), predicate)
}

inline fun <C : MutableCollection<Node>> Node.filterTo(destination: C, crossinline predicate: (Node) -> TraverseState): C {
    NodeTraversor.filter(object: NodeFilter {
        override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
            val result = predicate(node)
            if (result.match) {
                destination.add(node)
            }
            return result.state
        }
    }, this)
    return destination
}

fun Node.filter(seq: Int): Node? {
    var result: Node? = null
    NodeTraversor.filter(object: NodeFilter {
        override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
            return when {
                sequence < seq -> NodeFilter.FilterResult.CONTINUE
                sequence == seq -> {
                    result = node
                    NodeFilter.FilterResult.SKIP_ENTIRELY
                }
                else -> NodeFilter.FilterResult.SKIP_ENTIRELY
            }
        }
    }, this)

    return result
}

/**
 * Find posterity matches the condition
 * */
fun Node.find(predicate: (Node) -> Boolean): List<Node> {
    return collectIf(predicate)
}

fun Node.selectFirst(predicate: (Node) -> Boolean): Node {
    return selectFirstOrNull(predicate) ?:throw NoSuchElementException("Node contains no descendant matching the predicate.")
}

fun Node.selectFirstOrNull(predicate: (Node) -> Boolean): Node? {
    var result: Node? = null

    NodeTraversor.filter(object: NodeFilter {
        override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
            return if (predicate(node)) {
                result = node
                NodeFilter.FilterResult.STOP
            }
            else NodeFilter.FilterResult.CONTINUE
        }
    }, this)
    return result
}

fun Node.first(predicate: (Node) -> Boolean) = selectFirst(predicate)

fun Node.any(predicate: (Node) -> Boolean): Boolean {
    return selectFirstOrNull(predicate) != null
}

fun Node.none(predicate: (Node) -> Boolean) = !any(predicate)

fun Node.all(predicate: (Node) -> Boolean): Boolean {
    var r = true

    NodeTraversor.filter(object: NodeFilter {
        override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
            return if (!predicate(node)) {
                r = false
                NodeFilter.FilterResult.STOP
            }
            else NodeFilter.FilterResult.CONTINUE
        }
    }, this)

    return r
}

/**
 * Notice: do not provide default value for offset, it overrides the default version in Node
 * offset is 1 based
 * */
fun Node.select(query: String, offset: Int, limit: Int = Int.MAX_VALUE): Elements {
    if (this !is Element) {
        return Elements()
    }

    return PowerSelector.select(query, this, offset, limit)
}

fun <O> Node.select(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE, transformer: (Element) -> O): List<O> {
    return if (this is Element) {
        PowerSelector.select(query, this, offset, limit, transformer)
    } else listOf()
}

/**
 * TODO: Jsoup native supported selectTo
 * */
inline fun <R : Any, C : MutableCollection<in R>> Node.selectTo(destination: C,
        query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE, transformer: (Element) -> R) {
    if (this is Element) {
        select(query, offset, limit).mapTo(destination) { transformer(it) }
    }
}

inline fun <R : Any> Node.selectNotNull(
    query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE, transformer: (Element) -> R?
): List<R> {
    return if (this is Element) {
        select(query, offset, limit).mapNotNull { transformer(it) }
    } else listOf()
}

inline fun <R : Any, C : MutableCollection<in R>> Node.selectNotNullTo(
    destination: C, query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE, transformer: (Element) -> R?
) {
    if (this is Element) {
        select(query, offset, limit).mapNotNullTo(destination) { transformer(it) }
    }
}

@JvmOverloads
fun Node.select2(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): Elements {
    return select(query, offset, limit)
}

/**
 * Safe variant of [select]: never throws on a malformed query, splits top-level
 * comma-separated branches and skips invalid ones. See [PowerSelector.selectSafely].
 */
@JvmOverloads
fun Node.selectSafely(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): Elements {
    return if (this is Element) {
        PowerSelector.selectSafely(query, this, offset, limit)
    } else Elements()
}

fun Node.selectFirstOrNull(query: String): Element? {
    return (this as? Element)?.let { PowerSelector.selectFirst(query, it) }
}

fun <O> Node.selectFirstOrNull(query: String, transformer: (Element) -> O): O? {
    return selectFirstOrNull(query)?.let(transformer)
}

fun Node.selectFirstOptional(query: String): Optional<Element> {
    return Optional.ofNullable(selectFirstOrNull(query))
}

@JvmOverloads
fun Node.selectTexts(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): List<String> {
    return select(query, offset, limit) { it.text() }
}

@JvmOverloads
fun Node.selectFirstText(query: String, defaultValue: String = "") = firstTextOrNull(query) ?: defaultValue

fun Node.selectFirstTextOrNull(query: String) = selectFirstOrNull(query)?.text()

fun Node.selectFirstTextOptional(query: String) = Optional.ofNullable(firstTextOrNull(query))

@JvmOverloads
fun Node.firstText(query: String, defaultValue: String = "") = selectFirstText(query, defaultValue)

fun Node.firstTextOrNull(query: String) = selectFirstTextOrNull(query)

fun Node.firstTextOptional(query: String) = selectFirstTextOptional(query)

@JvmOverloads
fun Node.selectAttributes(query: String, attrName: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): List<String> {
    return select(query, offset, limit) { it.attr(attrName) }
}

@JvmOverloads
fun Node.selectFirstAttribute(query: String, attrName: String, defaultValue: String = "") =
    firstAttributeOrNull(query, attrName) ?: defaultValue

fun Node.selectFirstAttributeOrNull(query: String, attrName: String) =
    selectFirstOrNull(query)?.attr(attrName)

fun Node.selectFirstAttributeOptional(query: String, attrName: String) =
    Optional.ofNullable(firstAttributeOrNull(query, attrName))

@JvmOverloads
fun Node.firstAttribute(query: String, attrName: String, defaultValue: String = "") =
    selectFirstAttribute(query, attrName, defaultValue)

fun Node.firstAttributeOrNull(query: String, attrName: String) = selectFirstAttributeOrNull(query, attrName)

fun Node.firstAttributeOptional(query: String, attrName: String) = selectFirstAttributeOptional(query, attrName)

/**
 * TODO: experimental
 * TODO: may not as efficient as Node.collectIfTo since very call of e.nextElementSibling() generate a new element list
 * */
inline fun <C : MutableCollection<Element>> Element.collectIfTo(destination: C, crossinline filter: (Element) -> Boolean): C {
    ElementTraversor.traverse(this) { if (filter(it)) { destination.add(it) } }
    return destination
}

@JvmOverloads
fun Node.selectHyperlinks(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): List<Hyperlink> {
    val cssQuery = appendSelectorIfMissing(query, "a")

//    return select(cssQuery, offset, limit).mapNotNull {
//        it.takeIf { UrlUtils.isStandard(it.absUrl("href")) }
//            ?.let { Hyperlink(it.absUrl("href"), it.cleanText, referrer = baseUri()) }

    return select(cssQuery, offset, limit).asSequence()
        .map { it to it.absUrl("href") }
        .filter { URLUtils.isStandard(it.second) }
        .map { Hyperlink(it.second, it.first.cleanText, href = it.second, referrer = it.first.baseUri()) }
        .toList()
}

private fun Element.anchorOrNull() = absUrl("href").takeIf { URLUtils.isStandard(it) }
        ?.let { GeoAnchor(it, cleanText, cssSelector(), rectangle) }

@JvmOverloads
fun Node.selectAnchors(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): List<GeoAnchor> {
    val cssQuery = appendSelectorIfMissing(query, "a")
    return select(cssQuery, offset, limit) { it.anchorOrNull() }.filterNotNull()
//    return select(cssQuery, offset, limit).mapNotNull {
//        it.takeIf { UrlUtils.isStandard(it.absUrl("href")) }
//            ?.let { GeoAnchor(it.absUrl("href"), it.cleanText, it.cssSelector(), it.rectangle) }
//    }
}

@JvmOverloads
fun Node.selectImages(query: String, offset: Int = 1, limit: Int = Int.MAX_VALUE): List<String> {
    val cssQuery = appendSelectorIfMissing(query, "img")
    return select(cssQuery, offset, limit) { it.absUrl("src").takeIf { URLUtils.isStandard(it) } }
        .filterNotNull()
}

/**
 * Append the given element selector to the css query if the query does not already
 * select that element type, e.g. append `img` to `div.gallery` to select images inside
 * the gallery: `div.gallery img`.
 *
 * Whitespace inside pseudo-class arguments (`:expr(width > 200)`, `:contains(Some Text)`)
 * and inside quoted attribute values is part of the selector argument, not a selector
 * separator. Splitting on raw whitespace would rewrite `img:expr(width > 200)` into
 * `img:expr(width > 200) img`, which silently matches nothing.
 *
 * @see <a href="https://github.com/platonai/Browser4base/issues/5">issue #5</a>
 */
fun appendSelectorIfMissing(cssQuery: String, appendix: String): String {
    val q = cssQuery.replace("\\s+".toRegex(), " ").trim()
    val ap = appendix.trim()

    val parts = topLevelParts(q)
    // consider: body > div:nth-child(10) > ul > li:nth-child(3) > a:nth-child(2)
    if (parts.isEmpty() || !parts.last().startsWith(ap, ignoreCase = true)) {
        return "$q $ap"
    }

    return q
}

/**
 * Split a css query at whitespace that is not inside parentheses, brackets or quoted
 * strings. Spaces in pseudo-class arguments and attribute values must be kept intact,
 * e.g. `img:expr(width > 200)` or `a:contains(Some Text)` must not be split.
 */
private fun topLevelParts(cssQuery: String): List<String> {
    val parts = mutableListOf<String>()
    val part = StringBuilder()
    var depth = 0
    var quote: Char? = null

    for (c in cssQuery) {
        if (quote != null) {
            part.append(c)
            if (c == quote) {
                quote = null
            }
            continue
        }

        when {
            c == '"' || c == '\'' -> {
                quote = c
                part.append(c)
            }

            c == '(' || c == '[' -> {
                ++depth
                part.append(c)
            }

            c == ')' || c == ']' -> {
                if (depth > 0) {
                    --depth
                }
                part.append(c)
            }

            c == ' ' && depth == 0 -> {
                parts.add(part.toString())
                part.setLength(0)
            }

            else -> part.append(c)
        }
    }

    if (part.isNotEmpty()) {
        parts.add(part.toString())
    }

    return parts
}
