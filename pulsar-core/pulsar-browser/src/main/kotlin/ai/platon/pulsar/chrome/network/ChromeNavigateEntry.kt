package ai.platon.pulsar.chrome.network

import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSent
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSentExtraInfo
import ai.platon.cdt.kt.protocol.events.network.ResponseReceived
import ai.platon.cdt.kt.protocol.events.page.FrameNavigated
import ai.platon.cdt.kt.protocol.types.network.Cookie
import ai.platon.cdt.kt.protocol.types.network.ResourceType
import ai.platon.pulsar.api.model.NavigateEntry
import ai.platon.pulsar.common.getLogger
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

class ChromeNavigateEntry(
    private val navigateEntry: NavigateEntry
) {
    private val logger = getLogger(this)

    private val tracer = logger.takeIf { it.isTraceEnabled }

    companion object {
        private val cookieMapper = jacksonObjectMapper()
            .setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)
    }

    fun updateStateBeforeRequestSent(event: RequestWillBeSent, extraInfo: RequestWillBeSentExtraInfo? = null) {
        updateStateBeforeRequestSent0(event, extraInfo)
    }

    fun updateStateAfterResponseReceived(event: ResponseReceived) {
        updateStateAfterResponseReceived0(event)
    }

    fun updateStateAfterFrameNavigated(event: FrameNavigated) {
        if (event.frame.parentId == null) {
            navigateEntry.mainFrameId = event.frame.id
        }
    }

    /**
     * Check if this is a minor resource.
     *
     * References:
     * * [CDP Resource Check](https://chatgpt.com/s/t_68fcbdcd8c64819180900928074c6ee7)
     * */
    fun isMinorResource(event: RequestWillBeSent): Boolean {
        val type = event.type ?: return true
        return navigateEntry.mainFrameReceived && isMinorResource(type)
    }

    private fun updateStateBeforeRequestSent0(event: RequestWillBeSent, extraInfo: RequestWillBeSentExtraInfo?) {
        val count = navigateEntry.networkRequestCount.incrementAndGet()

        // TODO: handle redirection

        // The first request, it should be the main HTML document
        if (logger.isDebugEnabled && count == 1 && event.type != ResourceType.DOCUMENT) {
            // It might be a redirection, prefetch, or just an image
            var url = event.request.url
            if (url.startsWith("data:")) {
                url = "data:xxx(...ignored)"
            }
            logger.debug(
                "The resource type of the first request is {}, requests: {} | {}",
                event.type, navigateEntry.networkRequestCount, url
            )
        }

        if (isMainDocumentRequest(event)) {
            val headers = mutableMapOf<String, Any>()
            event.request.headers.forEach { (key, value) -> if (value != null) headers[key] = value }

            if (navigateEntry.mainRequestReceived) {
                // A redirect hop (or a re-request) of the very same navigation: keep the id of
                // the request that started it, follow the chain to the URL that commits, and
                // remember the hop id so its response can still be matched.
                navigateEntry.updateMainDocumentHop(event.requestId, event.request.url)
            } else {
                navigateEntry.updateMainRequest(event.requestId, headers, event.request.url)
            }

            // Extract cookies from extraInfo if available
            extraInfo?.let { info ->
                val cookies = extractCookies(info)
                if (cookies.isNotEmpty()) {
                    navigateEntry.updateMainRequestCookies(cookies)
                }
            }
        }
    }

    private fun extractCookies(extraInfo: RequestWillBeSentExtraInfo): List<Map<String, String>> {
        val cookies = mutableListOf<Map<String, String>>()

        // RequestWillBeSentExtraInfo contains associatedCookies which includes blocked cookies
        // For now, we extract cookies that were actually sent (not blocked)
        extraInfo.associatedCookies.forEach { blockedCookie ->
            // Only include cookies that were not blocked
            if (blockedCookie.blockedReasons.isEmpty()) {
                blockedCookie.cookie.let { cookie ->
                    cookies.add(serializeCookie(cookie))
                }
            }
        }

        return cookies
    }

    private fun serializeCookie(cookie: Cookie): Map<String, String> {
        return cookieMapper.readValue(cookieMapper.writeValueAsString(cookie))
    }

    private fun updateStateAfterResponseReceived0(event: ResponseReceived) {
        val count = navigateEntry.networkResponseCount.incrementAndGet()
        val response = event.response

        // TODO: handle redirection

        // The first response, it should be the main HTML document
        if (logger.isDebugEnabled && count == 1 && event.type != ResourceType.DOCUMENT) {
            var url = response.url
            if (url.startsWith("data:")) {
                url = "data:xxx(...ignored)"
            }
            // It might be a redirection, prefetch, or just an image
            logger.debug(
                "The resource type of the first response is {}, responses: {} | {}",
                event.type, navigateEntry.networkResponseCount, url
            )
        }

        if (isMajorResponseReceived(event)) {
            tracer?.trace("onResponseReceived | driver, document | {}", event.requestId)
            val headers = mutableMapOf<String, Any>()
            response.headers.forEach { (key, value) -> if (value != null) headers[key] = value }
            navigateEntry.updateMainResponse(response.status, response.statusText, headers)
        }
    }

    /**
     * Whether [event] is a request for the main document of this navigation.
     *
     * A subframe navigation is a `DOCUMENT` request too, so once the main frame id is known the
     * frame id is used to tell them apart. Before that, the first `DOCUMENT` request is taken as
     * the main document — the same assumption the previous `!mainFrameReceived` check made, but
     * without letting the arrival order of `Page.frameNavigated` suppress the record for good.
     *
     * That ordering is exactly what left `NavigateEntry.mainRequestId` blank for navigations
     * whose frame event beat the network event (redirects committed from cache, same-document
     * navigations followed by a real one, late frame events from the previous document), which
     * in turn made callers reject legitimate redirect captures. See issue #9.
     */
    private fun isMainDocumentRequest(event: RequestWillBeSent): Boolean {
        if (event.type != ResourceType.DOCUMENT) return false

        val mainFrameId = navigateEntry.mainFrameId
        val eventFrameId = event.frameId
        if (mainFrameId != null && eventFrameId != null && eventFrameId != mainFrameId) {
            // A subframe navigation, never the main document.
            return false
        }

        return true
    }

    /**
     * Whether [event] is the main document response of this navigation.
     *
     * Matches the response by frame id (subframe document responses are ignored) and by the main
     * document request chain (initial request id and redirect hops), regardless of whether
     * `Page.frameNavigated` arrived before or after the network event. When neither the frame id
     * nor a main request id is known yet, the first `DOCUMENT` response is accepted as a fallback.
     */
    private fun isMajorResponseReceived(event: ResponseReceived): Boolean {
        if (event.type != ResourceType.DOCUMENT) return false

        val mainFrameId = navigateEntry.mainFrameId
        val eventFrameId = event.frameId
        if (mainFrameId != null && eventFrameId != null && eventFrameId != mainFrameId) {
            // A subframe document response.
            return false
        }

        val mainRequestId = navigateEntry.mainRequestId
        if (mainRequestId.isNotBlank()) {
            if (navigateEntry.isMainDocumentRequestId(event.requestId)) {
                return true
            }
            // A redirect hop may have received a new request id before its request event was seen;
            // accept it only when it clearly belongs to the main frame.
            return eventFrameId != null && eventFrameId == mainFrameId
        }

        // Neither request id nor frame id is known yet: take the document response.
        return true
    }

    private fun isMinorResource(type: ResourceType): Boolean {
        return type in listOf(
            ResourceType.FONT,
            ResourceType.MEDIA,
            ResourceType.IMAGE,
        )
    }
}
