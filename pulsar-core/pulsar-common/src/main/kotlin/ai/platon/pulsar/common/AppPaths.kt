package ai.platon.pulsar.common

import ai.platon.pulsar.common.DateTimes.PATH_SAFE_FORMATTER_11
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.concurrent.ConcurrentExpiringLRUCache
import ai.platon.pulsar.common.urls.URLUtils
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.commons.codec.digest.DigestUtils
import org.apache.commons.lang3.RandomStringUtils
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory

/**
 * Created by Vincent on 18-3-23.
 * Copyright @ 2013-2023 Platon AI. All rights reserved
 */
object AppPaths {

    private var initialized = false
    private val CACHE = ConcurrentExpiringLRUCache<String, Any>()

    val SYS_TMP_DIR: Path = Paths.get(AppContext.TMP_DIR)
    val SYS_USER_DIR: Path = Paths.get(AppContext.USER_DIR)
    val SYS_USER_HOME: Path = Paths.get(AppContext.USER_HOME)

    /**
     * The directory for the user's default browser.
     *
     * NOTE: Chrome DevTools remote debugging requires a non-default data directory. Specify this using --user-data-dir.
     *
     * The placeholder directory for the user's default browser. This is a placeholder, actually no data dir
     * should be specified, so the browser driver opens a browser just like a normal user opens it.
     * The actual data dir of user's browser are different on different operating systems, for example,
     * on linux, chrome's data dir is: ~/.config/google-chrome/
     */
    val SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER: Path = SYS_TMP_DIR.resolve(".SYSTEM_DEFAULT_DATA_DIR_PLACEHOLDER")
    val SYSTEM_DEFAULT_BROWSER_CONTEXT_DIR_PLACEHOLDER: Path = SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER

    // Directory for symbolic links, this path should be as short as possible
    val SYS_TMP_LINKS_DIR: Path = SYS_TMP_DIR.resolve("ln")

    val DATA_DIR: Path = AppContext.APP_DATA_DIR

    val CONFIG_DIR: Path = AppContext.APP_DATA_DIR.resolve("config")

    val CONFIG_AVAILABLE_DIR: Path = CONFIG_DIR.resolve("conf-available")

    val CONFIG_ENABLED_DIR: Path = CONFIG_DIR.resolve("conf-enabled")

    val BROWSER_DATA_DIR: Path = DATA_DIR.resolve("browser")

    /**
     * The segment layout of the built-in engine. Every Chromium-named path below is derived
     * from it, so the legacy names live in exactly one place ([EnginePaths.chromium]).
     */
    private val CHROMIUM_PATHS: EnginePaths = EnginePaths.chromium()

    val CHROME_DATA_DIR_PROTOTYPE: Path =
        browserDataDir(CHROMIUM_PATHS).resolve("prototype/google-chrome")

    val CONTEXT_DEFAULT_DIR: Path = browserDataDir(CHROMIUM_PATHS).resolve("default")

    val LOCAL_DATA_DIR: Path = DATA_DIR.resolve("data")

    val LOCAL_STORAGE_DIR = LOCAL_DATA_DIR.resolve("store")

    val LOCAL_TEST_DATA_DIR = LOCAL_DATA_DIR.resolve("test")

    val LOCAL_TEST_WEB_PAGE_DIR = LOCAL_TEST_DATA_DIR.resolve("web")

    val TMP_DIR = AppContext.APP_TMP_DIR

    val PROC_TMP_DIR = AppContext.APP_PROC_TMP_DIR

    val PROC_TMP_TMP_DIR = PROC_TMP_DIR.resolve("tmp")

    val CACHE_DIR = PROC_TMP_DIR.resolve("cache")

    val WEB_CACHE_DIR = CACHE_DIR.resolve("web")

    val DOC_EXPORT_DIR = WEB_CACHE_DIR.resolve("export")

    val WEB_SCREENSHOT_DIR = WEB_CACHE_DIR.resolve("screenshot")

    val FILE_CACHE_DIR = CACHE_DIR.resolve("files")

    val PROMPT_CACHE_DIR = CACHE_DIR.resolve("prompts")

    val REPORT_DIR = PROC_TMP_DIR.resolve("report")

    val METRICS_DIR = REPORT_DIR.resolve("metrics")

    val SCRIPT_DIR = PROC_TMP_DIR.resolve("scripts")

    val TEST_DIR = PROC_TMP_DIR.resolve("test")

    val CONTEXT_BASE_DIR = PROC_TMP_DIR.resolve("context")

    val CONTEXT_GROUP_BASE_DIR = CONTEXT_BASE_DIR.resolve("groups")

    val CONTEXT_DEFAULT_GROUP_DIR = CONTEXT_GROUP_BASE_DIR.resolve("default")

    val CONTEXT_TMP_DIR = CONTEXT_BASE_DIR.resolve("tmp")

    val CONTEXT_TMP_GROUP_BASE_DIR = CONTEXT_TMP_DIR.resolve("groups")

    val CONTEXT_TMP_DEFAULT_GROUP_DIR = CONTEXT_TMP_GROUP_BASE_DIR.resolve("default")

    /**
     * The virtual context root for externally-attached browsers (CDP attach, browser
     * extension relay, etc.). This is a logical namespace only: the directory is never
     * created on disk, because an attached browser owns its own user data dir on its own
     * machine. Browser ids rooted here are classified as "external" (see ProfileId.isExternal)
     * and are rejected by the browser launch funnels.
     * */
    val CONTEXT_EXTERNAL_DIR: Path = CONTEXT_BASE_DIR.resolve("external")

    /**
     * Proxy directory
     * */
    val PROXY_BASE_DIR = DATA_DIR.resolve("proxy")

    val PROXY_ARCHIVE_DIR = PROXY_BASE_DIR.resolve("proxies-archived")

    val PATH_LOCAL_COMMAND = TMP_DIR.resolve("pulsar-commands")

    val PATH_UNREACHABLE_HOSTS = REPORT_DIR.resolve("unreachable-hosts.txt")

    private val tmpDirStr get() = TMP_DIR.toString()
    private val procTmpDirStr get() = PROC_TMP_DIR.toString()
    private val homeDirStr get() = DATA_DIR.toString()

    @Synchronized
    fun initialize() {
        if (initialized) {
            return
        }

        // Keep this list explicit so that startup does not require reflection in a native image.
        val requiredDirectories = listOf(
            SYS_TMP_LINKS_DIR,
            DATA_DIR,
            CONFIG_DIR,
            CONFIG_AVAILABLE_DIR,
            CONFIG_ENABLED_DIR,
            BROWSER_DATA_DIR,
            CHROME_DATA_DIR_PROTOTYPE,
            CONTEXT_DEFAULT_DIR,
            LOCAL_DATA_DIR,
            LOCAL_STORAGE_DIR,
            LOCAL_TEST_DATA_DIR,
            LOCAL_TEST_WEB_PAGE_DIR,
            TMP_DIR,
            PROC_TMP_DIR,
            PROC_TMP_TMP_DIR,
            CACHE_DIR,
            WEB_CACHE_DIR,
            DOC_EXPORT_DIR,
            WEB_SCREENSHOT_DIR,
            FILE_CACHE_DIR,
            PROMPT_CACHE_DIR,
            REPORT_DIR,
            METRICS_DIR,
            SCRIPT_DIR,
            TEST_DIR,
            CONTEXT_BASE_DIR,
            CONTEXT_GROUP_BASE_DIR,
            CONTEXT_DEFAULT_GROUP_DIR,
            CONTEXT_TMP_DIR,
            CONTEXT_TMP_GROUP_BASE_DIR,
            CONTEXT_TMP_DEFAULT_GROUP_DIR,
            PROXY_BASE_DIR,
            PROXY_ARCHIVE_DIR,
        )

        val requiredFiles = listOf(
            PATH_LOCAL_COMMAND,
            PATH_UNREACHABLE_HOSTS,
        )

        requiredDirectories.forEach { Files.createDirectories(it) }
        requiredFiles.forEach { path ->
            path.parent?.let { Files.createDirectories(it) }
            if (!Files.exists(path)) {
                Files.createFile(path)
            }
        }

        initialized = true
    }

    init {
        runCatching { initialize() }
    }

    /**
     * Resolve the given path parts to a path.
     * Copy from JDK 22 for backward compatibility.
     * */
    fun resolve(base: Path, first: String, vararg more: String): Path {
        var result = base.resolve(first)
        for (s in more) {
            result = result.resolve(s)
        }
        return result
    }

    /**
     * Converts a path string, or a sequence of strings that when joined form a path string, to a [Path],
     * but only in the application's home directory.
     *
     * @param   first
     *          the path string or initial part of the path string
     * @param   more
     *          additional strings to be joined to form the path string
     *
     * @return  the resulting [Path]
     *
     * @throws  java.nio.file.InvalidPathException if the path string cannot be converted to a [Path]
     *
     * @see java.io.FileSystem#getPath
     * @see Path#of(String,String...)
     */
    fun get(first: String, vararg more: String): Path = Paths.get(homeDirStr, first.removePrefix(homeDirStr), *more)

    /**
     * Get a path of the application's temporary directory.
     *
     * A typical application temporary directory is:
     *
     * ```powershell
     * $env:Temp/pulsar-$env:USERNAME/
     * ```
     *
     * TODO: fix me: assertTrue(path2.startsWith(AppPaths.TMP_DIR))
     * ```kotlin
     * assertTrue(path2.startsWith(AppPaths.TMP_DIR), "$path -> $path2")
     * ```
     *
     * @param first the first part of the path
     * @param more the rest parts of the path
     */
    fun getTmpDirectory(first: String, vararg more: String): Path = resolve(TMP_DIR, first, *more)

    /**
     * Get a random path of the process's temporary directory.
     *
     * A typical process temporary directory is:
     *
     * ```powershell
     * $env:TMP/pulsar-$env:USERNAME/
     * ```
     *
     * @param prefix the prefix of the directory name
     * @param suffix the suffix of the directory name
     *
     * @return the path in the process's temporary directory
     * */
    fun getRandomTmpDirectory(prefix: String = "", suffix: String = ""): Path =
        getTmpDirectory(prefix, RandomStringUtils.secure().nextAlphabetic(18), suffix)

    /**
     * Get a path of the process's temporary directory.
     *
     * A typical process temporary directory is:
     *
     * ```powershell
     * $env:TMP/pulsar-$env:USERNAME/
     * ```
     *
     * @param first the first part of the path
     * @param more the rest parts of the path
     *
     * @return the path in the process's temporary directory
     * */
    fun getProcTmpDirectory(first: String, vararg more: String): Path = resolve(PROC_TMP_DIR, first, *more)

    /**
     * Get a path of the temporary directory in the process's temporary directory.
     *
     * A typical process temporary directory is:
     *
     * ```powershell
     * $env:TMP/pulsar-$env:USERNAME/
     * ```
     *
     * And the tmp-tmp directory is:
     *
     * ```powershell
     * $env:TMP/pulsar-$env:USERNAME/tmp
     * ```
     *
     * * @param first the first part of the path
     * @param more the rest parts of the path
     *
     * @return the path in the process's temporary directory
     * */
    fun getProcTmpTmpDirectory(first: String, vararg more: String): Path =
        resolve(PROC_TMP_DIR.resolve("tmp"), first, *more)

    /**
     * Get a path of the temporary directory in the process's temporary directory.
     *
     * A typical process temporary directory is:
     *
     * ```powershell
     * $env:TMP/pulsar-$env:USERNAME/tmp/
     * ```
     *
     * @param prefix the prefix of the directory name
     * @param suffix the suffix of the directory name
     * @return the path in the process's temporary directory
     * */
    fun getRandomProcTmpTmpPath(prefix: String = "", suffix: String = ""): Path =
        getProcTmpTmpDirectory(prefix + RandomStringUtils.secure().nextAlphabetic(18) + suffix)

    fun getContextGroupDir(group: String) = CONTEXT_GROUP_BASE_DIR.resolve(group)

    /**
     * The browser data root of an engine, e.g. `browser/chrome` or `browser/moli`.
     * */
    fun browserDataDir(engine: EnginePaths): Path = BROWSER_DATA_DIR.resolve(engine.profileDirName)

    /**
     * The directory that owns the sequential contexts of [group] for [engine], e.g.
     * `context/groups/default/PULSAR_CHROME` (Chromium) or `context/groups/default/moli`.
     * */
    fun contextBaseDir(group: String, engine: EnginePaths) =
        getContextGroupDir(group).resolve(engine.sequentialDirName)

    /**
     * The directory that owns the temporary contexts of [group] for [engine].
     * */
    fun getTmpContextBaseDir(group: String, engine: EnginePaths) =
        getTmpContextGroupDir(group).resolve(engine.sequentialDirName)

    /**
     * Chromium/legacy alias: the sequential base dir of a [BrowserType].
     *
     * Kept unchanged for backward compatibility — the directory segment is the enum name,
     * exactly as before the engine SPI existed.
     * */
    fun getContextBaseDir(group: String, browserType: BrowserType) = getContextGroupDir(group).resolve(browserType.name)

    fun getTmpContextGroupDir(group: String) = CONTEXT_TMP_GROUP_BASE_DIR.resolve(group)

    fun getTmpContextBaseDir(group: String, browserType: BrowserType) =
        getTmpContextGroupDir(group).resolve(browserType.name)

    /**
     * Create the browser data roots of [engine] on demand.
     *
     * [initialize] still creates the historical Chromium roots because Chromium is the default
     * engine; a non-Chromium engine gets its roots here, when it actually needs them, so an
     * unused engine never leaves an empty product-named directory behind.
     * */
    fun ensureEngineDirectories(engine: EnginePaths) {
        val dataDir = browserDataDir(engine)
        Files.createDirectories(dataDir.resolve("prototype"))
        Files.createDirectories(dataDir.resolve("default"))
    }

    /**
     * Detect the auxiliary log directory which is used for non-logback-logs.
     * */
    fun detectAuxiliaryLogDir(): Path {
        return CACHE.computeIfAbsent("AUXILIARY_LOG_DIR") { detectAuxiliaryLogDir0() } as Path
    }

    /**
     * Generates a random string that is compatible with file paths and can be used as a file name.
     * The generated string consists of an optional prefix, a random alphabetic string of 18 characters,
     * and an optional suffix.
     *
     * @param prefix the prefix of the name
     * @param suffix the suffix of the name
     * @return the random string
     * */
    fun random(prefix: String = "", suffix: String = ""): String =
        "$prefix${RandomStringUtils.secure().nextAlphabetic(18)}$suffix"

    /**
     * Generates a path-compatible, hex string that can be used as a file name.
     *
     * This function takes a URI, hashes it using MD5, and then constructs a string by
     * concatenating the provided prefix, the hashed value, and the provided suffix.
     * The resulting string is suitable for use as a file name.
     *
     * @param uri The URI to be hashed. This is the input string that will be converted
     *            into a hex string using MD5 hashing.
     * @param prefix The prefix to be added before the hashed value. This is optional
     *               and defaults to an empty string if not provided.
     * @param suffix The suffix to be added after the hashed value. This is optional
     *               and defaults to an empty string if not provided.
     * @return A hex string that is the result of concatenating the prefix, the MD5
     *         hash of the URI, and the suffix. This string is suitable for use as a
     *         file name.
     */
    fun hex(uri: String, prefix: String = "", suffix: String = ""): String {
        // Generate the MD5 hash of the URI and construct the final string by
        // concatenating the prefix, the hash, and the suffix.
        return DigestUtils.md5Hex(uri).let { "$prefix$it$suffix" }
    }

    /**
     * Generates a path-compatible, hex string that can be used as a file name.
     *
     * This function takes a URI, hashes it using MD5.
     * The resulting string is suitable for use as a file name.
     *
     * @param uri The URI to be hashed. This is the input string that will be converted
     *            into a hex string using MD5 hashing.
     * @return A hex string that is the result of concatenating the prefix, the MD5
     *         hash of the URI, and the suffix. This string is suitable for use as a
     *         file name.
     */
    fun md5Hex(uri: String) = DigestUtils.md5Hex(uri)

    /**
     * Create a mock page path.
     * */
    fun mockPagePath(uri: String): Path {
        val filename = fromUri(uri, "", ".htm")
        return LOCAL_TEST_WEB_PAGE_DIR.resolve(filename)
    }

    /**
     * Create a filename compatible string from the given url.
     * */
    fun fromHost(url: URL): String {
        var host = url.host
        host = if (host.isBlank()) {
            // A host-less url such as file:/D:/probe/a.html has no authority to bucket on.
            // Use the scheme instead of collapsing every such url into "unknown".
            url.protocol.lowercase(Locale.ROOT).ifBlank { "unknown" }
        } else if (Strings.isIpLike(host) || Strings.isIpPortLike(host) || host == "localhost") {
            host
        } else {
            runCatching { "http://$host".toHttpUrlOrNull()?.topPrivateDomain() }.getOrNull() ?: "unknown"
        }

        return host.replace('.', '-')
    }

    /**
     * Create a filename compatible string from the given url.
     * */
    fun fromHost(url: String): String {
        return pathComponentOrNull(url) ?: "unknown"
    }

    /**
     * Returns the path component of the given url, or null if the url can not be mapped to one.
     *
     * http(s) urls are bucketed by host. Host-less urls that still carry a scheme, e.g.
     * `file:/D:/probe/a.html`, are bucketed by the scheme, so that distinct local files
     * do not share a single path component.
     * */
    private fun pathComponentOrNull(url: String): String? {
        URLUtils.getURLOrNull2(url)?.let { return fromHost(it) }

        val scheme = runCatching { URI(url).scheme }.getOrNull()?.lowercase(Locale.ROOT)
        return scheme?.takeIf { it.isNotBlank() }
    }

    @Deprecated("Use AppPaths.fromHost instead", replaceWith = ReplaceWith("AppPaths.fromHost(url)"))
    fun fromDomain(url: String) = fromHost(url)

    /**
     * Create a filename compatible string from the given uri, or null if the uri can not be
     * mapped to a unique filename.
     * */
    fun fromUriOrNull(uri: String, prefix: String = "", suffix: String = ""): String? {
        val dirForDomain = pathComponentOrNull(uri) ?: return null
        val fileId = md5Hex(uri)
        return "$prefix$dirForDomain-$fileId$suffix"
    }

    /**
     * Create a filename compatible string from the given uri.
     *
     * Note: an uri that can not be mapped to a unique filename falls back to `unknown`,
     * which is not unique. Callers that require uniqueness should use [fromUriOrNull].
     * */
    fun fromUri(uri: String, prefix: String = "", suffix: String = ""): String {
        return fromUriOrNull(uri, prefix, suffix) ?: "${prefix}unknown$suffix"
    }

    fun fromTime(time: LocalDateTime): String {
        return time.format(PATH_SAFE_FORMATTER_11)
    }

    fun fromTime(time: Instant): String {
        return fromTime(time.atZone(ZoneId.systemDefault()).toLocalDateTime())
    }

    fun fromNow(): String {
        return LocalDateTime.now().format(PATH_SAFE_FORMATTER_11)
    }

    /**
     * Create a symbolic link from the given uri.
     *
     * The symbolic link is url based, unique, shorter but not readable filename
     * */
    fun uniqueSymbolicLinkForUri(uri: String, suffix: String = ".htm"): Path {
        return SYS_TMP_LINKS_DIR.resolve(hex(uri, "", suffix))
    }

    private fun detectAuxiliaryLogDir0(): Path {
        val candidates = listOf(
            Paths.get("."),
            getProcTmpDirectory(""),
            getProcTmpTmpDirectory(""),
            getTmpDirectory(""),
            DATA_DIR
        ).map { it.resolve("logs") }
            .filter { it.isDirectory() && it.exists() }
            .sortedByDescending { it.getLastModifiedTime() }

        if (candidates.isNotEmpty()) {
            return candidates[0]
        }

        val fallback = SYS_TMP_DIR.resolve("pulsar").resolve("logs")
        Files.createDirectories(fallback)

        return fallback
    }
}
