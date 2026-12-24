package ai.platon.pulsar.ql.common

import ai.platon.pulsar.dom.Documents
import ai.platon.pulsar.ql.common.types.ValueDom
import ai.platon.pulsar.ql.common.types.ValueStringJSON
import ai.platon.pulsar.ql.common.types.ValueURI
import com.fasterxml.jackson.databind.JsonNode
import org.h2.api.ErrorCode
import org.h2.engine.SysProperties
import org.h2.message.DbException
import org.h2.util.JdbcUtils
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.net.URI
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Tag("Unit")
@Tag("Fast")
@DisplayName("PulsarObjectSerializer tests")
class PulsarObjectSerializerTest {

    private val serializer = PulsarObjectSerializer()

    private fun uniqueBaseUri(path: String = "page"): String =
        "https://example.com/test/$path/${UUID.randomUUID()}"

    private fun elementDom(html: String, baseUri: String, selector: String): ValueDom {
        val doc = Documents.parseBodyFragment(html, baseUri).unbox()
        val ele = doc.selectFirst(selector) ?: error("No element matches selector: $selector")
        return ValueDom.get(ele)
    }

    private fun formatVersion(): Int {
        val sample = serializer.serialize(ValueDom.NIL)
        return ByteBuffer.wrap(sample).getInt(4)
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    @Test
    @DisplayName("test serialize and deserialize ValueDom element round trip")
    fun testSerializeAndDeserializeValueDomElementRoundTrip() {
        val baseUri = uniqueBaseUri()
        val dom = elementDom(
            """<div id="greeting" class="box" data-index="7">Hello World</div>""",
            baseUri, "#greeting"
        )

        val bytes = serializer.serialize(dom)
        val result = serializer.deserialize(bytes)

        val restored = assertIs<ValueDom>(result)
        assertEquals(dom, restored)
        assertEquals("Hello World", restored.element.text())
        assertEquals("div", restored.element.tagName())
        assertEquals("7", restored.element.attr("data-index"))
        assertEquals(baseUri, restored.element.baseUri())
        assertNotSame(dom, restored)
        assertNotSame(dom.element, restored.element)

        val restoredAgain = serializer.deserialize(serializer.serialize(restored)) as ValueDom
        assertEquals(dom, restoredAgain)
        assertEquals(dom.outerHtml, restoredAgain.outerHtml)
    }

    @Test
    @DisplayName("test raw jsoup element is converted to ValueDom")
    fun testSerializeRawJsoupElement() {
        val baseUri = uniqueBaseUri()
        val doc = Jsoup.parseBodyFragment("""<div id="raw">Raw Element</div>""", baseUri)
        val ele = doc.selectFirst("#raw")!!

        val restored = serializer.deserialize(serializer.serialize(ele))

        val dom = assertIs<ValueDom>(restored)
        assertEquals("Raw Element", dom.element.text())
        assertEquals(baseUri, dom.element.baseUri())
        assertEquals("raw", dom.element.id())
    }

    @Test
    @DisplayName("test raw jsoup document is converted to ValueDom")
    fun testSerializeRawJsoupDocument() {
        val baseUri = uniqueBaseUri()
        val doc = Jsoup.parse(
            """<html><head><title>Raw Doc</title></head><body><p id="p">Body Text</p></body></html>""",
            baseUri
        )

        val restored = serializer.deserialize(serializer.serialize(doc))

        val dom = assertIs<ValueDom>(restored)
        assertTrue(dom.isDocument)
        val document = dom.element as Document
        assertEquals("Raw Doc", document.title())
        assertEquals(baseUri, document.baseUri())
        assertTrue(document.selectFirst("#p")!!.text().contains("Body Text"))
    }

    @Test
    @DisplayName("test ValueDom document root round trip")
    fun testSerializeDocumentValueDom() {
        val baseUri = uniqueBaseUri()
        val doc = Jsoup.parse(
            """<html><head><title>文档标题</title></head><body><h1>主标题</h1><p>正文内容</p></body></html>""",
            baseUri
        )
        val dom = ValueDom.get(doc)

        val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom

        assertTrue(restored.isDocument)
        val document = restored.element as Document
        assertEquals(baseUri, document.baseUri())
        assertEquals("文档标题", document.title())
        assertEquals("主标题", document.selectFirst("h1")?.text())
    }

    @Test
    @DisplayName("test ValueDom round trip preserves nested structure and attributes")
    fun testValueDomRoundTripPreservesNestedStructureAndAttributes() {
        val baseUri = uniqueBaseUri()
        val html = """<section id="list" data-config='{"key":"value"}'>""" +
            """<ul class="items"><li class="item active">A &amp; B</li>""" +
            """<li class="item">第二项 &lt;tag&gt;</li></ul></section>"""
        val doc = Documents.parseBodyFragment(html, baseUri).unbox()
        val dom = ValueDom.get(doc.selectFirst("#list")!!)

        val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom

        assertEquals(dom.element.text(), restored.element.text())
        assertEquals("""{"key":"value"}""", restored.element.attr("data-config"))
        assertEquals(2, restored.element.select("li.item").size)
        assertEquals("A & B", restored.element.select("li.item")[0].text())
        assertEquals("第二项 <tag>", restored.element.select("li.item")[1].text())
    }

    @Test
    @DisplayName("test ValueDom round trip with unicode content and identifiers")
    fun testValueDomRoundTripWithUnicode() {
        val baseUri = uniqueBaseUri() + "/中文路径?q=测试"
        val html = """<div id="中文Id" class="卡片 标题">你好，世界！😀🚀 价格：¥99.9</div>"""
        val dom = elementDom(html, baseUri, "#中文Id")
        val expectedText = dom.element.text()

        val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom

        assertEquals(expectedText, restored.element.text())
        assertEquals(dom.element.html(), restored.element.html())
        assertEquals(baseUri, restored.element.baseUri())
        assertEquals("中文Id", restored.element.id())
        assertEquals("卡片 标题", restored.element.className())
    }

    @Test
    @DisplayName("test ValueDom round trip for every element among identical siblings")
    fun testValueDomRoundTripForIdenticalSiblings() {
        val baseUri = uniqueBaseUri()
        val items = (1..10).joinToString("") { """<li class="item">项目-$it</li>""" }
        val doc = Documents.parseBodyFragment("""<ul id="items">$items</ul>""", baseUri).unbox()
        val elements = doc.select("#items li.item").toList()
        assertEquals(10, elements.size)

        val restoredTexts = elements.mapIndexed { index, ele ->
            val dom = ValueDom.get(ele)
            val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom
            assertEquals(dom, restored)
            assertEquals(ele.text(), restored.element.text(), "element index $index")
            restored.element.text()
        }

        assertEquals(elements.map { it.text() }, restoredTexts)
    }

    @Test
    @DisplayName("test large unicode ValueDom round trip")
    fun testLargeValueDomRoundTrip() {
        val baseUri = uniqueBaseUri()
        val bigText = "大文本内容ABC😀".repeat(10_000)
        val dom = elementDom("""<div id="big">$bigText</div>""", baseUri, "#big")

        val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom

        assertEquals(dom, restored)
        assertEquals(bigText, restored.element.text())
    }

    @Test
    @DisplayName("test nil ValueDom round trip")
    fun testNilValueDomRoundTrip() {
        val bytes = serializer.serialize(ValueDom.NIL)
        val restored = serializer.deserialize(bytes) as ValueDom

        assertTrue(restored.isDocument)
        assertEquals(ValueDom.NIL.element.baseUri(), restored.element.baseUri())
        assertTrue((restored.element as Document).body().text().isEmpty())
    }

    @Test
    @DisplayName("test second serialization of same document uses cached hint")
    fun testSecondSerializationUsesCachedHint() {
        val baseUri = uniqueBaseUri()
        val content = "缓存内容-${UUID.randomUUID()}"
        val dom = elementDom("""<div id="cache-target">$content</div>""", baseUri, "#cache-target")

        val first = serializer.serialize(dom)
        val second = serializer.serialize(dom)

        assertTrue(
            second.size < first.size,
            "expected cached payload to be smaller, first=${first.size}, second=${second.size}"
        )

        val restoredFirst = serializer.deserialize(first) as ValueDom
        assertEquals(content, restoredFirst.element.text())

        val restoredSecond = serializer.deserialize(second) as ValueDom
        assertEquals(dom, restoredSecond)
        assertEquals(content, restoredSecond.element.text())
    }

    @Test
    @DisplayName("test cached hint without client cache fails fast")
    fun testCachedHintWithoutClientCacheFailsFast() {
        val baseUri = uniqueBaseUri()
        val content = "缺失客户端缓存-${UUID.randomUUID()}"
        val dom = elementDom("""<div id="miss">$content</div>""", baseUri, "#miss")

        val first = serializer.serialize(dom)
        val second = serializer.serialize(dom)
        assertTrue(second.size < first.size)

        // The full payload has never been deserialized, so the client cache has no entry.
        val ex = assertFailsWith<DbException> { serializer.deserialize(second) }
        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("Cached document is missing on the client"))
        assertTrue(ex.message!!.contains(baseUri))

        // Once the full payload arrives, the cached payload can be resolved.
        val full = serializer.deserialize(first) as ValueDom
        assertEquals(content, full.element.text())
        val resolved = serializer.deserialize(second) as ValueDom
        assertEquals(content, resolved.element.text())
    }

    @Test
    @DisplayName("test same base uri with different content does not collide")
    fun testSameBaseUriWithDifferentContentDoesNotCollide() {
        val baseUri = uniqueBaseUri()
        val domA = elementDom("""<div id="swap">First Content</div>""", baseUri, "#swap")
        val domB = elementDom("""<div id="swap">Second Content</div>""", baseUri, "#swap")

        val bytesA = serializer.serialize(domA)
        val bytesB = serializer.serialize(domB)

        val restoredA = serializer.deserialize(bytesA) as ValueDom
        val restoredB = serializer.deserialize(bytesB) as ValueDom

        assertEquals("First Content", restoredA.element.text())
        assertEquals("Second Content", restoredB.element.text())
    }

    @Test
    @DisplayName("test identical html with different base uri is independent")
    fun testIdenticalHtmlWithDifferentBaseUri() {
        val html = """<div id="same">Identical HTML</div>"""
        val baseUri1 = uniqueBaseUri()
        val baseUri2 = uniqueBaseUri()
        val dom1 = elementDom(html, baseUri1, "#same")
        val dom2 = elementDom(html, baseUri2, "#same")

        val bytes1 = serializer.serialize(dom1)
        val bytes2 = serializer.serialize(dom2)
        val restored1 = serializer.deserialize(bytes1) as ValueDom
        val restored2 = serializer.deserialize(bytes2) as ValueDom

        assertEquals("Identical HTML", restored1.element.text())
        assertEquals("Identical HTML", restored2.element.text())
        assertEquals(baseUri1, restored1.element.baseUri())
        assertEquals(baseUri2, restored2.element.baseUri())
    }

    @Test
    @DisplayName("test ValueStringJSON round trip with map class name")
    fun testValueStringJSONWithMapClassRoundTrip() {
        val json = """{"name":"商品","price":99.5,"tags":["a","b"],"nested":{"ok":true}}"""
        val value = ValueStringJSON.get(json, Map::class.java.name)

        val restored = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON

        assertEquals(json, restored.string)
        assertEquals(Map::class.java.name, restored.targetClassName)
        val obj = assertIs<Map<*, *>>(restored.getObject())
        assertEquals("商品", obj["name"])
        assertEquals(listOf("a", "b"), obj["tags"])
    }

    @Test
    @DisplayName("test ValueStringJSON with default class name round trip")
    fun testValueStringJSONWithDefaultClassRoundTrip() {
        val json = """{"a":1,"b":"x"}"""
        val value = ValueStringJSON.get(json)
        assertEquals(Any::class.java.name, value.targetClassName)

        val restored = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON

        assertEquals(json, restored.string)
        assertEquals(Any::class.java.name, restored.targetClassName)
        val node = assertIs<JsonNode>(restored.getObject())
        assertEquals(1, node["a"].asInt())
        assertEquals("x", node["b"].asText())
    }

    @Test
    @DisplayName("test ValueStringJSON preserves kotlin and java collection class names")
    fun testValueStringJSONPreservesCollectionClassNames() {
        val cases = listOf(
            "kotlin.collections.Map" to """{"k":"中文"}""",
            "kotlin.collections.List" to """["一","二","😀"]""",
            Map::class.java.name to """{"x":1}""",
            List::class.java.name to """[1,2,3]"""
        )

        for ((className, json) in cases) {
            val value = ValueStringJSON.get(json, className)
            val restored = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON
            assertEquals(json, restored.string, className)
            assertEquals(className, restored.targetClassName, className)
            val obj = restored.getObject()
            if (className.contains("Map")) {
                assertIs<Map<*, *>>(obj, className)
            } else {
                assertIs<List<*>>(obj, className)
            }
        }
    }

    @Test
    @DisplayName("test ValueStringJSON round trip with unicode and control characters")
    fun testValueStringJSONWithUnicodeAndControlCharacters() {
        val json = "{\"title\":\"中文标题😀\",\"line\":\"第一行\n第二行\t结束\",\"quote\":\"\\\"引号\\\"\"}"
        val value = ValueStringJSON.get(json, "kotlin.collections.Map")

        val restored = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON

        assertEquals(json, restored.string)
        assertEquals("kotlin.collections.Map", restored.targetClassName)
    }

    @Test
    @DisplayName("test empty ValueStringJSON round trip")
    fun testEmptyValueStringJSONRoundTrip() {
        val value = ValueStringJSON.get("", Map::class.java.name)

        val restored = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON

        assertEquals("", restored.string)
        assertEquals(Map::class.java.name, restored.targetClassName)
    }

    @Test
    @DisplayName("test large ValueStringJSON round trip exceeds writeUTF limit")
    fun testLargeValueStringJSONRoundTrip() {
        val payload = "数".repeat(100_000)
        val json = """{"data":"$payload"}"""
        val value = ValueStringJSON.get(json, Map::class.java.name)

        val bytes = serializer.serialize(value)
        val restored = serializer.deserialize(bytes) as ValueStringJSON

        assertEquals(json, restored.string)
        assertEquals(Map::class.java.name, restored.targetClassName)
        assertEquals(ValueStringJSON.type, ByteBuffer.wrap(bytes).getInt(0))
    }

    @Test
    @DisplayName("test ValueStringJSON with null content fails with serialization failed")
    fun testValueStringJSONWithNullContentFails() {
        val value = ValueStringJSON(null as String?)

        val ex = assertFailsWith<DbException> { serializer.serialize(value) }

        assertEquals(ErrorCode.SERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("null"))
    }

    @Test
    @DisplayName("test ValueURI round trip")
    fun testValueURIRoundTrip() {
        val cases = listOf(
            "https://example.com/path/to/page?q=test&lang=zh#section",
            "https://example.com/中文/路径?q=测试",
            "mailto:test@example.com",
            "file:///C:/temp/a%20b.html"
        )

        for (text in cases) {
            val value = ValueURI.get(text)
            val bytes = serializer.serialize(value)
            assertEquals(ValueURI.type, ByteBuffer.wrap(bytes).getInt(0))

            val restored = serializer.deserialize(bytes)
            assertIs<ValueURI>(restored)
            assertEquals(value, restored)
            assertEquals(text, restored.string)
            assertEquals(URI(text), restored.uri)
        }
    }

    @Test
    @DisplayName("test ValueURI with null content fails with serialization failed")
    fun testValueURIWithNullContentFails() {
        val value = ValueURI.get(null as URI?)

        val ex = assertFailsWith<DbException> { serializer.serialize(value) }

        assertEquals(ErrorCode.SERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("null"))
    }

    @Test
    @DisplayName("test deserializing invalid URI fails with deserialization failed")
    fun testDeserializeInvalidURIFails() {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueURI.type)
            out.writeInt(formatVersion())
            writeString(out, "http://exa mple.com/bad uri")
        }

        val ex = assertFailsWith<DbException> { serializer.deserialize(baos.toByteArray()) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("Invalid URI"))
    }

    @Test
    @DisplayName("test deserializing legacy version 1 ValueDom payload")
    fun testDeserializeLegacyValueDomPayload() {
        val baseUri = uniqueBaseUri("legacy")
        val html = """<html><head></head><body><div id="legacy">Legacy Content</div></body></html>"""
        val htmlBytes = html.toByteArray(StandardCharsets.US_ASCII)
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueDom.type)
            out.writeBytes(baseUri)
            out.write('\n'.code)
            out.writeBytes("#legacy")
            out.write('\n'.code)
            out.writeInt(htmlBytes.size)
            out.write(htmlBytes)
        }

        val restored = assertIs<ValueDom>(serializer.deserialize(baos.toByteArray()))

        assertEquals("Legacy Content", restored.element.text())
        assertEquals(baseUri, restored.element.baseUri())
        assertEquals("legacy", restored.element.id())
    }

    @Test
    @DisplayName("test deserializing legacy version 1 ValueStringJSON payload")
    fun testDeserializeLegacyValueStringJSONPayload() {
        val json = """{"legacy":true,"text":"旧数据"}"""
        val className = Map::class.java.name
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueStringJSON.type)
            out.writeUTF(json)
            out.writeUTF(className)
        }

        val restored = assertIs<ValueStringJSON>(serializer.deserialize(baos.toByteArray()))

        assertEquals(json, restored.string)
        assertEquals(className, restored.targetClassName)
    }

    @Test
    @DisplayName("test legacy payload with trailing bytes is rejected as unsupported version")
    fun testLegacyPayloadWithTrailingBytesIsRejected() {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueStringJSON.type)
            out.writeUTF("{}")
            out.writeUTF(Map::class.java.name)
            out.writeByte(1)
        }

        val ex = assertFailsWith<DbException> { serializer.deserialize(baos.toByteArray()) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("Unsupported serializer format version"))
    }

    @Test
    @DisplayName("test serializing unsupported types fails with serialization failed")
    fun testSerializeUnsupportedTypeFails() {
        val unsupported = listOf<Any>("plain text", 42, 3.14, mapOf("a" to 1))
        for (value in unsupported) {
            val ex = assertFailsWith<DbException>("value=$value") { serializer.serialize(value) }
            assertEquals(ErrorCode.SERIALIZATION_FAILED_1, ex.errorCode, "value=$value")
            assertTrue(ex.message!!.contains(value.javaClass.name), "message: ${ex.message}")
        }

        val nullEx = assertFailsWith<DbException> { serializer.serialize(null) }
        assertEquals(ErrorCode.SERIALIZATION_FAILED_1, nullEx.errorCode)
        assertTrue(nullEx.message!!.contains("null"))
    }

    @Test
    @DisplayName("test deserializing unknown type fails with deserialization failed")
    fun testDeserializeUnknownTypeFails() {
        val bytes = ByteBuffer.allocate(4).putInt(999).array()

        val ex = assertFailsWith<DbException> { serializer.deserialize(bytes) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("999"))
    }

    @Test
    @DisplayName("test deserializing unsupported format version fails")
    fun testDeserializeUnsupportedFormatVersionFails() {
        val bytes = ByteBuffer.allocate(8).putInt(ValueDom.type).putInt(999).array()

        val ex = assertFailsWith<DbException> { serializer.deserialize(bytes) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("999"))
    }

    @Test
    @DisplayName("test deserializing null bytes fails with deserialization failed")
    fun testDeserializeNullBytesFails() {
        val ex = assertFailsWith<DbException> { serializer.deserialize(null) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("null"))
    }

    @Test
    @DisplayName("test deserializing empty or truncated payload fails")
    fun testDeserializeTruncatedPayloadFails() {
        val dom = elementDom("<div>Truncated</div>", uniqueBaseUri(), "div")
        val domBytes = serializer.serialize(dom)

        assertFailsWith<EOFException> { serializer.deserialize(ByteArray(0)) }
        assertFailsWith<EOFException> { serializer.deserialize(domBytes.copyOf(4)) }
        assertFailsWith<EOFException> { serializer.deserialize(domBytes.copyOf(domBytes.size - 5)) }

        val jsonBytes = serializer.serialize(ValueStringJSON.get("""{"a":1}"""))
        assertFailsWith<EOFException> { serializer.deserialize(jsonBytes.copyOf(jsonBytes.size - 1)) }

        val uriBytes = serializer.serialize(ValueURI.get("https://example.com/"))
        assertFailsWith<EOFException> { serializer.deserialize(uriBytes.copyOf(uriBytes.size - 1)) }
    }

    @Test
    @DisplayName("test deserializing negative string length fails")
    fun testDeserializeNegativeStringLengthFails() {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueStringJSON.type)
            out.writeInt(formatVersion())
            out.writeInt(-1)
        }

        val ex = assertFailsWith<IOException> { serializer.deserialize(baos.toByteArray()) }

        assertTrue(ex.message!!.contains("Invalid string length"))
    }

    @Test
    @DisplayName("test deserializing a missing selector returns nil dom")
    fun testDeserializeMissingSelectorReturnsNilDom() {
        val html = """<html><head></head><body><div id="exists">content</div></body></html>"""
        val htmlBytes = html.toByteArray(StandardCharsets.UTF_8)
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueDom.type)
            out.writeInt(formatVersion())
            writeString(out, uniqueBaseUri())
            writeString(out, "#does-not-exist")
            writeString(out, UUID.randomUUID().toString())
            out.writeBoolean(false)
            out.writeInt(htmlBytes.size)
            out.write(htmlBytes)
        }

        val result = serializer.deserialize(baos.toByteArray())

        assertSame(ValueDom.NIL, result)
    }

    @Test
    @DisplayName("test deserializing a cached payload with unknown document fails fast")
    fun testDeserializeCachedPayloadWithUnknownDocumentFailsFast() {
        val baseUri = uniqueBaseUri()
        val documentId = UUID.randomUUID().toString()
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(ValueDom.type)
            out.writeInt(formatVersion())
            writeString(out, baseUri)
            writeString(out, "html > body > div")
            writeString(out, documentId)
            out.writeBoolean(true)
        }

        val ex = assertFailsWith<DbException> { serializer.deserialize(baos.toByteArray()) }

        assertEquals(ErrorCode.DESERIALIZATION_FAILED_1, ex.errorCode)
        assertTrue(ex.message!!.contains("Cached document is missing on the client"))
        assertTrue(ex.message!!.contains(baseUri))
        assertTrue(ex.message!!.contains(documentId))
    }

    @Test
    @DisplayName("test serialized payload header contains type and format version")
    fun testSerializedPayloadHeader() {
        val dom = elementDom("<div>Header</div>", uniqueBaseUri(), "div")
        val domBytes = serializer.serialize(dom)
        val domHeader = ByteBuffer.wrap(domBytes)
        assertEquals(ValueDom.type, domHeader.getInt(0))
        assertEquals(formatVersion(), domHeader.getInt(4))
        assertTrue(domBytes.size < 1024, "Serialized bytes should be trimmed, but was ${domBytes.size}")

        val jsonBytes = serializer.serialize(ValueStringJSON.get("{}"))
        val jsonHeader = ByteBuffer.wrap(jsonBytes)
        assertEquals(ValueStringJSON.type, jsonHeader.getInt(0))
        assertEquals(formatVersion(), jsonHeader.getInt(4))
        assertTrue(jsonBytes.size < 1024, "Serialized bytes should be trimmed, but was ${jsonBytes.size}")

        val uriBytes = serializer.serialize(ValueURI.get("https://example.com/"))
        val uriHeader = ByteBuffer.wrap(uriBytes)
        assertEquals(ValueURI.type, uriHeader.getInt(0))
        assertEquals(formatVersion(), uriHeader.getInt(4))
        assertTrue(uriBytes.size < 1024, "Serialized bytes should be trimmed, but was ${uriBytes.size}")
    }

    @Test
    @DisplayName("test concurrent serialization and deserialization")
    fun testConcurrentSerializationAndDeserialization() {
        val threads = 8
        val iterations = 30
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val tasks = (0 until threads).map { threadIndex ->
                Callable {
                    repeat(iterations) { iteration ->
                        val baseUri = uniqueBaseUri()
                        val text = "线程-$threadIndex-轮次-$iteration-中文😀"
                        val dom = elementDom("""<div id="concurrent">$text</div>""", baseUri, "#concurrent")
                        val restored = serializer.deserialize(serializer.serialize(dom)) as ValueDom
                        assertEquals(text, restored.element.text())
                        assertEquals(baseUri, restored.element.baseUri())

                        val json = """{"thread":$threadIndex,"iteration":$iteration,"text":"$text"}"""
                        val value = ValueStringJSON.get(json, Map::class.java.name)
                        val restoredJson = serializer.deserialize(serializer.serialize(value)) as ValueStringJSON
                        assertEquals(json, restoredJson.string)
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("test H2Config installs PulsarObjectSerializer for H2 JdbcUtils")
    fun testH2ConfigInstallsSerializer() {
        H2Config.config()

        val installed = JdbcUtils.serializer
        assertIs<PulsarObjectSerializer>(installed)
        assertFalse(SysProperties.serializeJavaObject)
        assertIs<PulsarDataTypesHandler>(JdbcUtils.customDataTypesHandler)

        H2Config.config()
        assertSame(installed, JdbcUtils.serializer)

        val dom = elementDom("""<div id="h2">H2 集成测试 😀</div>""", uniqueBaseUri(), "#h2")
        val bytes = JdbcUtils.serialize(dom, null)
        val restored = assertIs<ValueDom>(JdbcUtils.deserialize(bytes, null))
        assertEquals("H2 集成测试 😀", restored.element.text())

        val uri = ValueURI.get("https://example.com/中文/路径")
        val uriBytes = JdbcUtils.serialize(uri, null)
        val restoredUri = assertIs<ValueURI>(JdbcUtils.deserialize(uriBytes, null))
        assertEquals(uri, restoredUri)

        val ex = assertFailsWith<DbException> { JdbcUtils.serialize("unsupported", null) }
        assertEquals(ErrorCode.SERIALIZATION_FAILED_1, ex.errorCode)
    }
}
