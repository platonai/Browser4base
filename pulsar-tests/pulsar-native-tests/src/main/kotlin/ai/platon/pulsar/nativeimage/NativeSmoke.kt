package ai.platon.pulsar.nativeimage

import ai.platon.cdt.kt.protocol.commands.Page
import ai.platon.cdt.kt.protocol.events.page.DomContentEventFired
import ai.platon.cdt.kt.protocol.support.annotations.EventName
import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.types.page.AppManifest
import ai.platon.cdt.kt.protocol.types.page.Navigate
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.createDevToolsService
import ai.platon.pulsar.chrome.protocol.transport.DevToolsInvocationHandler
import ai.platon.pulsar.chrome.util.ProxyClasses
import ai.platon.pulsar.chrome.util.ReflectUtils
import ai.platon.pulsar.common.AppPaths
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.URI
import java.nio.file.Files
import java.util.Locale
import java.util.function.Consumer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation

data class NativeSmokePayload(val name: String, val count: Int)

/**
 * In-process CDP transport: answers every command with a canned response and can push
 * server-side events back to the dispatcher, without any real Chrome instance.
 */
private class LoopbackTransport(private val responder: (method: String, id: Long) -> String) : Transport {
    private val handlers = CopyOnWriteArrayList<Consumer<String>>()

    @Volatile
    private var open = true

    override val isOpen: Boolean get() = open

    override fun connect(uri: URI) {}

    override suspend fun send(message: String) {
        val node = MAPPER.readTree(message)
        val id = node.get("id")?.asLong() ?: 0L
        val method = node.get("method")?.asText().orEmpty()
        val response = responder(method, id)
        handlers.forEach { it.accept(response) }
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        handlers += consumer
    }

    override fun close() {
        open = false
    }

    /** Simulates a server-sent CDP event. */
    fun emit(json: String) {
        handlers.forEach { it.accept(json) }
    }

    companion object {
        private val MAPPER = ObjectMapper()
    }
}

fun main() {
    val t0 = System.nanoTime()

    // Trigger the startup path that used to depend on kotlin-reflect.
    AppPaths.initialize()
    check(Files.isDirectory(AppPaths.DATA_DIR)) { "Required data directory was not created: ${AppPaths.DATA_DIR}" }
    val tAppPaths = msSince(t0)

    val mapper = pulsarObjectMapper()
    val payload = NativeSmokePayload("pulsar", 4)
    val json = mapper.writeValueAsString(payload)
    val decoded = mapper.readValue(json, NativeSmokePayload::class.java)
    check(decoded == payload) { "Jackson round-trip failed: $decoded" }
    val tJson = msSince(t0)

    val proxy = verifyCdpProxies()
    val tProxy = msSince(t0)

    val cdp = runBlocking { verifyInMemoryCdp(t0) }
    val roundTrip = cdp.result

    val timing = "appPaths=%.2f json=%.2f proxy=%.2f cdpReady=%.2f firstCommand=%.2f total=%.2f"
        .format(Locale.US, tAppPaths, tJson, tProxy, cdp.connectMs, cdp.firstCommandMs, msSince(t0))

    println("native-smoke ok | dataDir=${AppPaths.DATA_DIR} | json=$json | cdp=$proxy | roundTrip=$roundTrip | timing(ms): $timing")
}

private fun msSince(start: Long) = (System.nanoTime() - start) / 1_000_000.0

private data class CdpTiming(val connectMs: Double, val firstCommandMs: Double, val result: String)

/**
 * Exercises the CDP dynamic-proxy path without a real Chrome: a standard JDK proxy over a
 * cdt-kt command interface, plus the reflection helpers used to resolve CDP return/event types.
 *
 * The proxy interfaces are registered in pulsar-browser's proxy-config.json; the reflection
 * metadata (method annotations and generic signatures) comes from reflect-config.json.
 */
private fun verifyCdpProxies(): String {
    val handler = DevToolsInvocationHandler(Any())
    val page: Page = ProxyClasses.createProxy(Page::class.java, handler)

    check(page.toString().isNotEmpty()) { "Proxy toString() failed" }
    check(page.hashCode() == System.identityHashCode(page)) { "Proxy hashCode() failed" }
    check(page.equals(page)) { "Proxy equals() failed" }

    // Resolve a suspend command's return type from the Continuation generic signature.
    val getAppManifest = Page::class.java.getMethod("getAppManifest", Continuation::class.java)
    val (returnType, _) = ReflectUtils.resolveReturnType(getAppManifest)
    check(returnType == AppManifest::class.java) { "Unexpected CDP return type: ${returnType.name}" }

    // Resolve an event payload type and its @EventName annotation.
    val onDomContentEventFired = Page::class.java.getMethod("onDomContentEventFired", EventHandler::class.java)
    val eventType = ReflectUtils.getJavaClass(onDomContentEventFired)
    check(eventType == DomContentEventFired::class.java) { "Unexpected CDP event type: ${eventType.name}" }
    val eventName = onDomContentEventFired.getAnnotation(EventName::class.java)?.value
    checkNotNull(eventName) { "Missing @EventName on ${onDomContentEventFired.name}" }

    return "${page.javaClass.simpleName}(${returnType.simpleName},$eventName)"
}

/**
 * Drives the real [ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl] over loopback
 * transports: a suspend command returns a deserialized DTO, and a pushed CDP event reaches its
 * listener. This validates Jackson binding plus the full command/event path in the native image.
 */
private suspend fun verifyInMemoryCdp(t0: Long): CdpTiming {
    val browser = LoopbackTransport { _, id -> """{"id":$id,"result":{}}""" }
    val target = LoopbackTransport { method, id ->
        when (method) {
            "Page.navigate" -> """{"id":$id,"result":{"frameId":"F1","loaderId":"L1"}}"""
            else -> """{"id":$id,"result":{}}"""
        }
    }

    val devTools = createDevToolsService(browser, target)
    val connectMs = msSince(t0)
    try {
        val navigate: Navigate = devTools.page.navigate("about:blank", null, null, null, null)
        val firstCommandMs = msSince(t0)
        check(navigate.frameId == "F1" && navigate.loaderId == "L1") { "Unexpected navigate result: $navigate" }

        val received = CompletableDeferred<DomContentEventFired>()
        val listener = devTools.page.onDomContentEventFired(EventHandler { event -> received.complete(event) })
        target.emit("""{"method":"Page.domContentEventFired","params":{"timestamp":1.5}}""")
        val event = withTimeout(5_000) { received.await() }
        listener.off()

        check(event.timestamp == 1.5) { "Unexpected event payload: $event" }
        return CdpTiming(connectMs, firstCommandMs, "Navigate(${navigate.frameId},${navigate.loaderId}),event(${event.timestamp})")
    } finally {
        devTools.close()
    }
}
