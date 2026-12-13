package ai.platon.pulsar.common

import ai.platon.pulsar.common.AppPaths.fromHost
import ai.platon.pulsar.common.AppPaths.fromUri
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.URL

class AppPathsTest {

    @Test
        @DisplayName("test fromHost with URL")
    fun testFromhostWithUrl() {
        // 正常情况
        assertEquals("baidu-com", fromHost(URI.create("http://www.baidu.com").toURL()))
        assertEquals("taobao-com", fromHost(URI.create("https://www.taobao.com").toURL()))

        // IP 地址
        assertEquals("127-0-0-1", fromHost(URI.create("http://127.0.0.1").toURL()))

        // IP 地址带端口
        assertEquals("192-168-1-1", fromHost(URI.create("http://192.168.1.1:8080").toURL()))

        // 本地主机
        assertEquals("localhost", fromHost(URI.create("http://localhost").toURL()))

        // URL with unknown TLD (but syntactically valid)
        assertEquals("invalid-url", fromHost(URI.create("http://invalid.url").toURL()))
    }

    @Test
        @DisplayName("test fromHost with String")
    fun testFromhostWithString() {
        // 正常情况
        assertEquals("baidu-com", fromHost("http://www.baidu.com"))
        assertEquals("taobao-com", fromHost("https://www.taobao.com"))
        assertEquals("ebay-com", fromHost("https://www.ebay.com"))

        // 无效 URL
        assertEquals("unknown", fromHost("invalid-url"))
    }

    @Test
        @DisplayName("test fromUri")
    fun testFromuri() {
        // 正常情况
        assertEquals("pre-baidu-com-ddcd696103c7865a3301ac293b27c55c-post", fromUri("http://www.baidu.com/some/path?query=param", "pre-", "-post"))

        // 无效 URL
        assertEquals("pre-unknown-post", fromUri("invalid-url", "pre-", "-post"))

        // 带前缀和后缀
        assertEquals(
            "pre-baidu-com-ddcd696103c7865a3301ac293b27c55c-post",
            fromUri("http://www.baidu.com/some/path?query=param", "pre-", "-post")
        )

        // 只有前缀
        assertEquals("pre-baidu-com-ddcd696103c7865a3301ac293b27c55c", fromUri("http://www.baidu.com/some/path?query=param", "pre-"))

        // 只有后缀
        assertEquals("baidu-com-ddcd696103c7865a3301ac293b27c55c-post", fromUri("http://www.baidu.com/some/path?query=param", "", "-post"))
    }

    @Test
        @DisplayName("test host-less file urls are bucketed by scheme and keep unique names")
    fun testFileUrlPathComponents() {
        val a = "file:///D:/probe/a.html"
        val b = "file:///D:/probe/b.html"

        assertEquals("file", fromHost(a))
        assertEquals("file", fromHost(b))
        assertEquals("file", fromHost(URI.create(a).toURL()))

        assertEquals("file-${AppPaths.md5Hex(a)}.html", fromUri(a, "", ".html"))
        assertEquals("file-${AppPaths.md5Hex(b)}.html", fromUri(b, "", ".html"))
        assertNotEquals(fromUri(a, "", ".html"), fromUri(b, "", ".html"))
    }

    @Test
        @DisplayName("test fromUriOrNull rejects urls that can not be mapped to a unique name")
    fun testFromUriOrNull() {
        assertNotNull(AppPaths.fromUriOrNull("file:///D:/probe/a.html"))
        assertNull(AppPaths.fromUriOrNull("invalid-url"))
        // fromUri keeps the legacy, non-unique fallback for other call sites
        assertEquals("unknown.html", fromUri("invalid-url", "", ".html"))
    }


}
