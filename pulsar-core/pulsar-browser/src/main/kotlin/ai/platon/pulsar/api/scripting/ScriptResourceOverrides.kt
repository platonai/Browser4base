package ai.platon.pulsar.api.scripting

import ai.platon.pulsar.common.ResourceLoader
import ai.platon.pulsar.common.getLogger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap

/**
 * Deterministic overrides for injected runtime JS resources (issue #24).
 *
 * A resource is addressed by its classpath name, e.g. `js/dom_rect.js`; a bare file name
 * (`dom_rect.js`) is normalized to the same key. An override replaces the whole resource at its
 * original position in the bundle — it is never appended as an extra script.
 *
 * Precedence, independent of classpath/JAR order:
 * 1. an explicit programmatic override registered through [register];
 * 2. a file in the override directory ([OVERRIDE_DIR_PROPERTY]), named either `<name>.js` or
 *    `js/<name>.js`;
 * 3. the classpath resource read through [ResourceLoader].
 *
 * Only resources already present in a bundle's resource list can be replaced. Registering an
 * unknown name is accepted but never injected, so this API cannot append new scripts.
 *
 * External preload scripts (`browser/js/preload/{page-world,isolated-world}` and
 * `browser/js/preload`) keep their existing append-only semantics: they are neither overridden nor
 * removed by this registry and still follow the base resources they are appended to.
 *
 * With no override registered and no override file present, resolution falls back to the exact
 * classpath lookup and transformation used before, so generated bundles stay byte-for-byte
 * unchanged.
 */
class ScriptResourceOverrides {

    /** A resolved resource content together with the label of its effective source. */
    data class ResolvedResource(val content: String, val source: String)

    companion object {
        /**
         * System property naming a directory whose files replace same-named base resources.
         * Files may be placed at `<dir>/<name>.js` or `<dir>/js/<name>.js`.
         */
        const val OVERRIDE_DIR_PROPERTY = "pulsar.js.override.dir"

        private val logger = getLogger(this)

        /**
         * Normalize a resource name to the canonical `js/<file>.js` form.
         */
        @JvmStatic
        fun normalizeResourceName(resourceName: String): String {
            val normalized = resourceName.trim().replace('\\', '/').removePrefix("./").removePrefix("/")
            return if (normalized.contains('/')) normalized else "js/$normalized"
        }

        /** Every resource name that belongs to one of the generated bundles. */
        @JvmStatic
        fun isKnownResource(resourceName: String): Boolean {
            val name = normalizeResourceName(resourceName)
            return name in ScriptLoader.RESOURCES ||
                name in DualWorldScriptLoader.PAGE_WORLD_RESOURCES ||
                name in DualWorldScriptLoader.ISOLATED_WORLD_RESOURCES
        }
    }

    private val suppliers = ConcurrentHashMap<String, () -> String>()

    /**
     * Register a whole-file replacement for [resourceName].
     *
     * @return `true` when [resourceName] belongs to a generated bundle, `false` when it is an
     *   unknown name (stored but never injected).
     */
    fun register(resourceName: String, content: String): Boolean = register(resourceName) { content }

    /**
     * Register a dynamic whole-file replacement for [resourceName]. The supplier is evaluated
     * each time a bundle is (re)generated, so [reload] observes changed content.
     *
     * @return `true` when [resourceName] belongs to a generated bundle, `false` when it is an
     *   unknown name (stored but never injected).
     */
    fun register(resourceName: String, contentSupplier: () -> String): Boolean {
        val name = normalizeResourceName(resourceName)
        suppliers[name] = contentSupplier
        return isKnownResource(name).also { known ->
            if (!known) {
                logger.warn(
                    "Registered JS resource override for unknown resource '{}'; it will not be injected. " +
                        "Overrides only replace resources that are already part of a bundle.",
                    name
                )
            }
        }
    }

    /** Remove the explicit override for [resourceName], falling back to the file/classpath source. */
    fun unregister(resourceName: String) {
        suppliers.remove(normalizeResourceName(resourceName))
    }

    /** Remove every explicit override. */
    fun clear() {
        suppliers.clear()
    }

    /**
     * Resolve [resourceName] through the precedence chain: explicit override, override file,
     * classpath resource.
     *
     * @param confuse the loader's line transformation; applied identically to every source so an
     *   override behaves like the resource it replaces.
     */
    fun resolve(resourceName: String, confuse: (String) -> String): ResolvedResource {
        val name = normalizeResourceName(resourceName)

        suppliers[name]?.let { supplier ->
            return ResolvedResource(confuseContent(supplier(), confuse), "api-registered")
        }

        overrideDirFile(name)?.let { file ->
            val content = Files.readString(file)
            return ResolvedResource(confuseContent(content, confuse), "file:$file")
        }

        val content = ResourceLoader.readAllLines(name).joinToString("\n") { confuse(it) }
        return ResolvedResource(content, "classpath")
    }

    private fun confuseContent(content: String, confuse: (String) -> String): String {
        return content.lines().joinToString("\n") { confuse(it) }
    }

    /**
     * Resolve the override file for [resourceName] in the directory named by
     * [OVERRIDE_DIR_PROPERTY], if configured. Both `<dir>/js/<file>.js` and `<dir>/<file>.js` are
     * accepted; the nested path wins when both exist.
     */
    private fun overrideDirFile(resourceName: String): Path? {
        val dirProperty = System.getProperty(OVERRIDE_DIR_PROPERTY)?.trim()
        if (dirProperty.isNullOrEmpty()) {
            return null
        }

        val dir = runCatching { Paths.get(dirProperty) }.getOrNull() ?: return null
        if (!Files.isDirectory(dir)) {
            return null
        }

        val fileName = resourceName.substringAfterLast('/')
        val candidates = listOf(
            dir.resolve(resourceName),
            dir.resolve(fileName),
        )
        return candidates.firstOrNull { Files.isRegularFile(it) && Files.isReadable(it) }
    }
}
