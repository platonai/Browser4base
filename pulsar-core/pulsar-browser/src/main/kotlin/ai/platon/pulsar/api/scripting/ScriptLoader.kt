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

open class ScriptLoader(
    val confuser: ScriptConfuser,
    val jsPropertyNames: List<String>
) {
    companion object {
        private val logger = getLogger(this)

        private val jsInitParameters: MutableMap<String, Any> = mutableMapOf()

        /**
         * addInitParameter("ATTR_ELEMENT_NODE_DATA", AppConstants.PULSAR_ATTR_ELEMENT_NODE_DATA)
         * addInitParameter("ATTR_COMPUTED_STYLE", AppConstants.PULSAR_ATTR_COMPUTED_STYLE)
         * */
        fun addInitParameter(name: String, value: String) {
            jsInitParameters[name] = value
        }

        val RESOURCES = """
            stealth.js
            configs.js
            tree_walker.js
            node_ops.js
            node_ext_data.js
            feature_calculator.js
            __pulsar_utils__.js
            dom_rect.js
            dom_style.js
            dom_text.js
        """.trimIndent().split("\n").map { "js/" + it.trim() }.toMutableList()
    }

    private val jsCache: MutableMap<String, String> = LinkedHashMap()

    /**
     * Overrides of the injected runtime JS resources, addressed by resource name (issue #24).
     */
    val resourceOverrides = ScriptResourceOverrides()

    /**
     * The JavaScript code to inject into the browser.
     * */
    private var preloadJs = ""

    init {
        initDefaultJsParameters()
    }

    /**
     * Replace the injected resource [resourceName] with [content] as a whole file.
     *
     * @return `true` when the resource belongs to the generated bundle, `false` for an unknown name.
     */
    @Synchronized
    fun registerResourceOverride(resourceName: String, content: String): Boolean =
        resourceOverrides.register(resourceName, content).also { invalidate() }

    /**
     * Replace the injected resource [resourceName] with content supplied dynamically. The supplier
     * is re-evaluated on every [reload].
     *
     * @return `true` when the resource belongs to the generated bundle, `false` for an unknown name.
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
        preloadJs = ""
        jsCache.clear()
    }

    /**
     * Make sure generatePreloadJs is thread safe
     * */
    @Synchronized
    fun getPreloadJs(reload: Boolean = false): String {
        if (reload) {
            preloadJs = ""
        }

        if (preloadJs.isEmpty()) {
            load()
        }

        return preloadJs
    }

    @Synchronized
    fun reload() {
        load()
    }

    private fun load(): String {
        jsCache.clear()
        val sources = LinkedHashMap<String, String>()

        val sb = StringBuilder()

        val jsVariables = generatePredefinedJsConfig()
        sb.appendLine(jsVariables).appendLine("\n\n\n")

        loadExternalResource(sources)
        loadDefaultResource(sources)
        jsCache.values.joinTo(sb, ";\n")

        preloadJs = sb.toString()

        reportPreloadJs(preloadJs, sources)

        return preloadJs
    }

    private fun generatePredefinedJsConfig(): String {
        // Note: Json-2.6.2 does not recognize MutableMap, but knows Map
        val configs = pulsarObjectMapper().writeValueAsString(jsInitParameters.toMap())

        // set predefined variables shared between JavaScript and jvm program
        val configVar = confuser.confuse("__pulsar_CONFIGS")
        return """
            ;
            let $configVar = $configs;
        """.trimIndent()
    }

    private fun loadDefaultResource(sources: MutableMap<String, String>) {
        RESOURCES.filter { !it.startsWith("#") }.distinct().associateWithTo(jsCache) { name ->
            val resolved = resourceOverrides.resolve(name, confuser::confuse)
            sources[name] = resolved.source
            resolved.content
        }
    }

    private fun loadExternalResource(sources: MutableMap<String, String>) {
        val dir = AppPaths.BROWSER_DATA_DIR.resolve("browser/js/preload")
        if (Files.isDirectory(dir)) {
            dir.listDirectoryEntries()
                .filter { it.isReadable() }
                .filter { it.toString().endsWith(".js") }
                .associateTo(jsCache) {
                    sources[it.toString()] = "preload:$it"
                    it.toString() to Files.readString(it)
                }
        }
    }

    private fun reportPreloadJs(script: String, sources: Map<String, String>) {
        val dir = AppPaths.REPORT_DIR.resolve("browser/js")
        Files.createDirectories(dir)
        val report = Files.writeString(dir.resolve("preload.gen.js"), script)
        writeSourceReport(dir, "preload.sources.txt", sources)
        logger.info("Generated js: file://$report")
    }

    private fun writeSourceReport(dir: java.nio.file.Path, filename: String, sources: Map<String, String>) {
        val content = sources.entries.joinToString("\n") { (resource, source) -> "$resource\t$source" } + "\n"
        Files.writeString(dir.resolve(filename), content)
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
