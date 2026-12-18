package ai.platon.pulsar.api.scripting

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.scripting.ScriptConfuser
import ai.platon.pulsar.common.AppPaths
import ai.platon.pulsar.common.config.AppConstants
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import java.nio.file.Files
import kotlin.io.path.isReadable
import kotlin.io.path.listDirectoryEntries

/**
 * Dual-world script loader that separates scripts for Page World and Isolated World.
 *
 * Architecture:
 * - Page World: Only stealth patches and minimal hooks for anti-detection
 * - Isolated World: Full Browser4 runtime with DOM utilities and feature calculators
 *
 * This separation ensures:
 * 1. Page JavaScript cannot access or detect the Browser4 runtime
 * 2. The runtime remains isolated and secure
 * 3. CDP can still access the runtime for browser automation
 */
open class DualWorldScriptLoader(
    val confuser: ScriptConfuser, val jsPropertyNames: List<String>
) {
    companion object {
        private val logger = getLogger(this)

        private val jsInitParameters: MutableMap<String, Any> = mutableMapOf()

        /**
         * Scripts that should be injected into the Page World.
         * These are minimal stealth patches and fingerprint patches only.
         */
        val PAGE_WORLD_RESOURCES = listOf(
            "js/stealth.js"
        )

        /**
         * Scripts that should be injected into the Isolated World.
         * These contain the full Browser4 runtime and utilities.
         */
        val ISOLATED_WORLD_RESOURCES = listOf(
            "js/configs.js",
            "js/tree_walker.js",
            "js/node_ops.js",
            "js/node_ext_data.js",
            "js/feature_calculator.js",
            "js/__pulsar_utils__.js",
            "js/dom_rect.js",
            "js/dom_style.js",
            "js/dom_text.js"
        )

        /**
         * Add initialization parameters that will be available to JavaScript.
         *
         * @param name The parameter name
         * @param value The parameter value
         */
        fun addInitParameter(name: String, value: String) {
            jsInitParameters[name] = value
        }
    }

    private val pageWorldCache: MutableMap<String, String> = LinkedHashMap()
    private val isolatedWorldCache: MutableMap<String, String> = LinkedHashMap()

    /**
     * Overrides of the injected runtime JS resources, shared by the page-world and isolated-world
     * bundles (issue #24).
     */
    val resourceOverrides = ScriptResourceOverrides()

    /**
     * The javascript code to inject into the Page World (anti-detection patches only).
     */
    private var pageWorldJs = ""

    /**
     * The javascript code to inject into the Isolated World (full runtime).
     */
    private var isolatedWorldJs = ""

    init {
        initDefaultJsParameters()
    }

    /**
     * Replace the injected resource [resourceName] with [content] as a whole file.
     *
     * @return `true` when the resource belongs to a generated bundle, `false` for an unknown name.
     */
    @Synchronized
    fun registerResourceOverride(resourceName: String, content: String): Boolean =
        resourceOverrides.register(resourceName, content).also { invalidate() }

    /**
     * Replace the injected resource [resourceName] with content supplied dynamically. The supplier
     * is re-evaluated on every [reload].
     *
     * @return `true` when the resource belongs to a generated bundle, `false` for an unknown name.
     */
    @Synchronized
    fun registerResourceOverride(resourceName: String, contentSupplier: () -> String): Boolean =
        resourceOverrides.register(resourceName, contentSupplier).also { invalidate() }

    /** Remove the override for [resourceName]. */
    @Synchronized
    fun unregisterResourceOverride(resourceName: String) {
        resourceOverrides.unregister(resourceName)
        invalidate()
    }

    /** Remove every registered resource override. */
    @Synchronized
    fun clearResourceOverrides() {
        resourceOverrides.clear()
        invalidate()
    }

    private fun invalidate() {
        pageWorldJs = ""
        isolatedWorldJs = ""
        pageWorldCache.clear()
        isolatedWorldCache.clear()
    }

    /**
     * Gets the Page World JavaScript (stealth patches only).
     *
     * @param reload Whether to reload the scripts from disk
     * @return The compiled Page World JavaScript
     */
    @Synchronized
    fun getPageWorldJs(reload: Boolean = false): String {
        if (reload) {
            pageWorldJs = ""
        }

        if (pageWorldJs.isEmpty()) {
            loadPageWorldScripts()
        }

        return pageWorldJs
    }

    /**
     * Gets the Isolated World JavaScript (full Browser4 runtime).
     *
     * @param reload Whether to reload the scripts from disk
     * @return The compiled Isolated World JavaScript
     */
    @Synchronized
    fun getIsolatedWorldJs(reload: Boolean = false): String {
        if (reload) {
            isolatedWorldJs = ""
        }

        if (isolatedWorldJs.isEmpty()) {
            loadIsolatedWorldScripts()
        }

        return isolatedWorldJs
    }

    /**
     * Reloads all scripts from disk.
     */
    @Synchronized
    fun reload() {
        loadPageWorldScripts()
        loadIsolatedWorldScripts()
    }

    /**
     * Loads Page World scripts (stealth patches).
     */
    private fun loadPageWorldScripts() {
        pageWorldCache.clear()
        val sources = LinkedHashMap<String, String>()

        val sb = StringBuilder()

        // Page World scripts should be minimal and not expose any configuration
        sb.appendLine("// Browser4 Page World - Stealth Patches Only")
        sb.appendLine("// These scripts run in the page context for anti-detection")
        sb.appendLine()

        loadDefaultResource(PAGE_WORLD_RESOURCES, pageWorldCache, sources)
        loadExternalResource("page-world", pageWorldCache, sources)

        pageWorldCache.values.joinTo(sb, ";\n")

        pageWorldJs = sb.toString()

        reportScript("page-world.gen.js", pageWorldJs, sources)
    }

    /**
     * Loads Isolated World scripts (full runtime).
     */
    private fun loadIsolatedWorldScripts() {
        isolatedWorldCache.clear()
        val sources = LinkedHashMap<String, String>()

        val sb = StringBuilder()

        // Isolated World gets full configuration
        val jsVariables = generatePredefinedJsConfig()
        sb.appendLine(jsVariables).appendLine("\n\n")

        sb.appendLine("// Browser4 Isolated World Runtime")
        sb.appendLine("// This code runs in an isolated world and is invisible to page JS")
        sb.appendLine()

        loadDefaultResource(ISOLATED_WORLD_RESOURCES, isolatedWorldCache, sources)
        loadExternalResource("isolated-world", isolatedWorldCache, sources)

        isolatedWorldCache.values.joinTo(sb, ";\n")

        isolatedWorldJs = sb.toString()

        reportScript("isolated-world.gen.js", isolatedWorldJs, sources)
    }

    private fun generatePredefinedJsConfig(): String {
        // Note: Json-2.6.2 does not recognize MutableMap, but knows Map
        val configs = pulsarObjectMapper().writeValueAsString(jsInitParameters.toMap())

        // Set predefined variables shared between javascript and jvm program
        val configVar = confuser.confuse("__pulsar_CONFIGS")
        return """
            ;
            let $configVar = $configs;
        """.trimIndent()
    }

    private fun loadDefaultResource(
        resources: List<String>,
        cache: MutableMap<String, String>,
        sources: MutableMap<String, String>,
    ) {
        resources.filter { !it.startsWith("#") }.distinct().associateWithTo(cache) { name ->
            val resolved = resourceOverrides.resolve(name, confuser::confuse)
            sources[name] = resolved.source
            resolved.content
        }
    }

    private fun loadExternalResource(
        subdirectory: String,
        cache: MutableMap<String, String>,
        sources: MutableMap<String, String>,
    ) {
        val dir = AppPaths.BROWSER_DATA_DIR.resolve("browser/js/preload/$subdirectory")
        if (Files.isDirectory(dir)) {
            dir.listDirectoryEntries().filter { it.isReadable() }.filter { it.toString().endsWith(".js") }
                .associateTo(cache) {
                    sources[it.toString()] = "preload:$it"
                    it.toString() to Files.readString(it)
                }
        }
    }

    private fun reportScript(filename: String, script: String, sources: Map<String, String>) {
        val dir = AppPaths.REPORT_DIR.resolve("browser/js")
        Files.createDirectories(dir)
        val report = Files.writeString(dir.resolve(filename), script)
        val sourceFilename = filename.removeSuffix(".gen.js") + ".sources.txt"
        val sourceContent = sources.entries.joinToString("\n") { (resource, source) -> "$resource\t$source" } + "\n"
        Files.writeString(dir.resolve(sourceFilename), sourceContent)
        logger.info("Generated js: file://$report")
    }

    private fun initDefaultJsParameters() {
        mapOf(
            "propertyNames" to jsPropertyNames,
            "viewPortWidth" to BrowserSettings.VIEWPORT.width,
            "viewPortHeight" to BrowserSettings.VIEWPORT.height,

            "META_INFORMATION_ID" to AppConstants.PULSAR_META_INFORMATION_ID,
            "SCRIPT_SECTION_ID" to AppConstants.PULSAR_SCRIPT_SECTION_ID,
            "ATTR_HIDDEN" to AppConstants.PULSAR_ATTR_HIDDEN,
            "ATTR_OVERFLOW_HIDDEN" to AppConstants.PULSAR_ATTR_OVERFLOW_HIDDEN,
            "ATTR_OVERFLOW_VISIBLE" to AppConstants.PULSAR_ATTR_OVERFLOW_VISIBLE,
            "ATTR_ELEMENT_NODE_VI" to AppConstants.PULSAR_ATTR_ELEMENT_NODE_VI,
            "ATTR_TEXT_NODE_VI" to AppConstants.PULSAR_ATTR_TEXT_NODE_VI,
            "ATTR_TEXT_NODE_VI_TRUNCATED" to AppConstants.PULSAR_ATTR_TEXT_NODE_VI_TRUNCATED,
            "TEXT_NODE_RECT" to "parent",
            "TEXT_NODE_RECT_MAX_PER_ELEMENT" to 0,
            "TEXT_NODE_RECT_MAX_TOTAL" to 0,
            "TEXT_NODE_RECT_SKIP_WHITESPACE" to true
        ).forEach { (name, value) -> jsInitParameters.getOrPut(name) { value } }
    }
}
