package ai.platon.pulsar.nativeimage

import ai.platon.cdt.kt.protocol.commands.Page
import ai.platon.cdt.kt.protocol.events.page.DomContentEventFired
import ai.platon.cdt.kt.protocol.support.annotations.EventName
import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.types.page.AppManifest
import ai.platon.pulsar.chrome.protocol.transport.DevToolsInvocationHandler
import ai.platon.pulsar.chrome.util.ProxyClasses
import ai.platon.pulsar.chrome.util.ReflectUtils
import ai.platon.pulsar.common.AppPaths
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import java.nio.file.Files
import kotlin.coroutines.Continuation

data class NativeSmokePayload(val name: String, val count: Int)

fun main() {
    // Trigger the startup path that used to depend on kotlin-reflect.
    AppPaths.initialize()
    check(Files.isDirectory(AppPaths.DATA_DIR)) { "Required data directory was not created: ${AppPaths.DATA_DIR}" }

    val mapper = pulsarObjectMapper()
    val payload = NativeSmokePayload("pulsar", 4)
    val json = mapper.writeValueAsString(payload)
    val decoded = mapper.readValue(json, NativeSmokePayload::class.java)
    check(decoded == payload) { "Jackson round-trip failed: $decoded" }

    val cdp = verifyCdpProxies()

    println("native-smoke ok | dataDir=${AppPaths.DATA_DIR} | json=$json | cdp=$cdp")
}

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
