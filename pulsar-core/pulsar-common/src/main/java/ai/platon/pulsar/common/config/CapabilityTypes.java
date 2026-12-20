package ai.platon.pulsar.common.config;

import ai.platon.pulsar.common.ExperimentalApi;

/**
 * Created by Vincent on 17-1-17.
 * Copyright @ 2013-2023 Platon AI. All rights reserved
 *
 * @author vincent
 * @version $Id: $Id
 */
public interface CapabilityTypes {

    ///////////////////////////////////////////////////
    // Common Parameters

    /**
     * The key to retrieve the application identity string, can be specified by system environment variable or system property.
     * <p>
     * The default value is the current username.
     * */
    String APP_ID_KEY = "app.ident";
    /**
     * The key to retrieve the application name, can be specified by system environment variable or system property.
     * */
    String APP_NAME_KEY = "app.name";
    /**
     * The key to retrieve the application version, can be specified by system environment variable or system property.
     * If not set, the version is resolved from the VERSION file.
     * */
    String APP_VERSION_KEY = "app.version";
    /**
     * The key to retrieve the profile, can be specified by system environment variable or system property.
     * */
    String PROFILE_KEY = "profile";
    /**
     * The key to retrieve the data directory, can be specified by system environment variable or system property.
     * */
    String APP_DATA_DIR_KEY = "app.data.dir";

    /**
     * The key to retrieve the base directory of the temporary files.
     * */
    String APP_TMP_BASE_DIR_KEY = "app.tmp.base.dir";

    /**
     * The key to explicitly set the project root directory, can be specified by system
     * environment variable or system property.
     * <p>
     * When set, {@link ai.platon.pulsar.common.code.ProjectUtils#findProjectRootDir()}
     * returns this directory directly, bypassing automatic beacon-file and module-based
     * detection. This is the primary mechanism for projects that consume Browser4 as a
     * library dependency — point this at your own project root to enable config file
     * loading, template resolution, and other project-relative lookups.
     *
     * @see ai.platon.pulsar.common.code.ProjectUtils#findProjectRootDir()
     * */
    String PROJECT_BASE_DIR_KEY = "project.base.dir";

    /**
     * Main loop
     * */
    String MAIN_LOOP_CONCURRENCY_OVERRIDE = "main.loop.concurrency.override";

    String PARAM_JOB_NAME = "job.name";

    /**
     * Application metrics
     * */
    String METRICS_ENABLED = "metrics.enabled";

    String PAGE_EVENT_CLASS = "page.eventHandlers.class";

    ///////////////////////////////////////////////////////////////////////////
    // Storage

    String STORAGE_CRAWL_ID = "storage.crawl.id";

    String STORAGE_SCHEMA_WEBPAGE = "storage.schema.webpage";

    String STORAGE_PREFERRED_SCHEMA_NAME = "preferred.schema.name";

    String STORAGE_DATA_STORE_CLASS = "storage.data.store.class";

    ///////////////////////////////////////////////////////////////////////////
    // Spring

    String APPLICATION_CONTEXT_CONFIG_LOCATION = "application.context.config.location";

    ///////////////////////////////////////////////////////////////////////////
    // Load phrase

    /**
     * Deactivate the fetch component, ensuring that all pages are loaded exclusively from storage
     * and never fetched from the Internet.
     * <p>
     * If a page is not found in the local storage, return WebPageImpl.NIL.
     * */
    String LOAD_DEACTIVATE_FETCH_COMPONENT = "load.deactivate.fetch.component";

    ///////////////////////////////////////////////////////////////////////////
    // Fetch phrase

    String FETCH_CONCURRENCY = "fetch.concurrency";

    String FETCH_TASK_TIMEOUT = "fetch.task.timeout";

    String FETCH_MAX_HOST_FAILURES = "fetch.max.host.failures";

    String FETCH_MAX_INTERVAL = "fetch.interval.max";

    String FETCH_DEFAULT_INTERVAL = "fetch.default.interval";

    /**
     * The maximum number of pages to export in fetch phrase.
     * */
    String FETCH_PAGE_AUTO_EXPORT_LIMIT = "fetch.page.auto.export.limit";

    /**
     * Fetch
     * */
    String FETCH_PAGE_LOAD_TIMEOUT = "fetch.page.load.timeout";
    String FETCH_SCRIPT_TIMEOUT = "fetch.script.timeout";
    String FETCH_SCROLL_DOWN_COUNT = "fetch.scroll.down.count";
    String FETCH_SCROLL_DOWN_INTERVAL = "fetch.scroll.down.interval";

    String FETCH_CLIENT_JS_COMPUTED_STYLES = "fetch.browser.client.js.computed.styles";
    String FETCH_CLIENT_JS_PROPERTY_NAMES = "fetch.browser.client.js.property.names";

    String FETCH_MAX_CONTENT_LENGTH = "fetch.max.content.length";

    ///////////////////////////////////////////////////////////////////////////
    // Privacy context
    /**
     * The mode of browser context, case-insensitive.
     * default, system_default, prototype, sequential, temporary
     * @deprecated Use {@code BROWSER_PROFILE_MODE} instead
     */
    @Deprecated
    String BROWSER_CONTEXT_MODE = "browser.profile.mode";
    /**
     * The mode of browser profile, case-insensitive.
     * default, system_default, prototype, sequential, temporary
     */
    String BROWSER_PROFILE_MODE = "browser.profile.mode";
    /**
     * The number of active privacy contexts.
     */
    String PRIVACY_CONTEXT_NUMBER = "privacy.context.number";
    /**
     * The number of active privacy contexts.
     */
    String BROWSER_CONTEXT_NUMBER = "browser.context.number";

    /**
     * @deprecated Use {@code MIN_SEQUENTIAL_BROWSER_PROFILE_NUMBER} instead
     * */
    @Deprecated
    String MIN_SEQUENTIAL_PRIVACY_AGENT_NUMBER = "min.sequential.privacy.agent.number";
    /**
     * The minimal number of sequential browser profiles, the active privacy contexts is chosen from them.
     * */
    String MIN_SEQUENTIAL_BROWSER_PROFILE_NUMBER = "min.sequential.privacy.agent.number";
    /**
     * The maximum number of sequential browser profiles, the active privacy contexts is chosen from them.
     * */
    String MAX_SEQUENTIAL_PRIVACY_AGENT_NUMBER = "max.sequential.privacy.agent.number";
    /**
     * The class name of browser profile generator
     * */
    String PRIVACY_AGENT_GENERATOR_CLASS = "privacy.agent.generator.class";
    String PRIVACY_MINOR_WARNING_FACTOR = "privacy.minor.warning.factor";

    String PRIVACY_CONTEXT_IDLE_TIMEOUT = "privacy.idle.timeout";

    String PRIVACY_CONTEXT_FAILURE_RATE_THRESHOLD = "privacy.failure.rate.threshold";
    String PRIVACY_MAX_WARNINGS = "privacy.max.warnings";
    String PRIVACY_CONTEXT_MIN_THROUGHPUT = "privacy.context.min.throughput";
    /**
     * The strategy to close privacy context: asap, lazy
     * */
    String PRIVACY_CONTEXT_CLOSE_LAZY = "privacy.close.strategy";


    ///////////////////////////////////////////////////////////////////////////
    // Browser

    String CHROME_PATH = "chrome.path";
    /**
     * The max value of tabs a browser can open
     */
    String BROWSER_MAX_OPEN_TABS = "browser.max.open.tabs";
    /**
     * The web driver to use
     * */
    String BROWSER_WEB_DRIVER_PRIORITY = "browser.web.driver.priority";
    String BROWSER_DRIVER_POOL_IDLE_TIMEOUT = "browser.driver.pool.idle.timeout";
    String BROWSER_TYPE = "browser.type";
    /**
     * The browser engine id, e.g. {@code chrome}, {@code moli}, {@code lightpanda}.
     *
     * The id is resolved through the {@code BrowserEngineProvider} SPI (issue #19). A blank
     * value means the default Chromium engine; an unknown non-blank value fails startup with a
     * clear error instead of silently falling back to Chrome.
     */
    String BROWSER_ENGINE = "browser.engine";
    /**
     * The CDP transport mode: {@code HTTP}, {@code BROWSER_WS} or {@code BROWSER_WS_FLATTEN}
     * (issue #20). When unset, the resolved engine's default transport is used.
     */
    String BROWSER_CDP_TRANSPORT = "browser.cdp.transport";
    /**
     * An explicit browser-level CDP endpoint ({@code ws://...}) for attach-style flows.
     */
    String BROWSER_CDP_ENDPOINT = "browser.cdp.endpoint";
    @ExperimentalApi
    String BROWSER_INCOGNITO = "browser.incognito";
    /**
     * The browser interact settings
     * */
    String BROWSER_INTERACT_SETTINGS = "browser.interact.settings";
    String BROWSER_DISPLAY_MODE = "browser.display.mode";

    String BROWSER_DELETE_ALL_COOKIES = "browser.delete.all.cookies";
    String BROWSER_RESPONSE_HANDLER = "browser.response.handler";
    /**
     * The probability to block urls specified by {@code WebDriver.addBlockedURLs}, between [0, 1]
     * */
    String BROWSER_RESOURCE_BLOCK_PROBABILITY = "browser.url.block.probability";
    String BROWSER_ENABLE_UA_OVERRIDING = "browser.enable.ua.overriding";
    String BROWSER_SPA_MODE = "browser.spa.mode";
    /**
     * Whether reuse the recovered drivers to serve new tasks.
     * */
    String BROWSER_REUSE_RECOVERED_DRIVERS = "browser.reuse.recovered.drivers";
    /**
     * Add a --no-sandbox flag to launch the chrome.
     *
     * When not configured, the default is the environment check: true on Linux when running as
     * root, inside a container, or inside WSL, where Chrome cannot use its sandbox. An explicit
     * value always wins.
     * */
    String BROWSER_LAUNCH_NO_SANDBOX = "browser.launch.no.sandbox";
    /**
     * The --ignore-certificate-errors Chrome argument, default is false so Chrome decides.
     *
     * Forcing it makes every subresource with an invalid certificate load normally, which a page
     * can observe. It also disables the session-level {@code Security.setIgnoreCertificateErrors}
     * path unless this key is enabled.
     */
    String BROWSER_LAUNCH_IGNORE_CERTIFICATE_ERRORS = "browser.launch.ignore.certificate.errors";
    String BROWSER_LAUNCH_SUPERVISOR_PROCESS = "browser.launch.supervisor.process";
    String BROWSER_LAUNCH_SUPERVISOR_PROCESS_ARGS = "browser.launch.supervisor.process.args";
    /**
     * Extra Chrome command-line arguments to add when launching the browser, configured in the
     * config file (e.g. application.properties), for example:
     *
     * browser.launch.chrome.args=--disable-features=Translate --proxy-server="http=foopy:80;ftp=foopy2"
     *
     * Arguments are separated by whitespace; double quotes can be used to group an argument
     * that contains whitespace. Each argument is passed to Chrome exactly as written.
     */
    String BROWSER_LAUNCH_CHROME_ARGS = "browser.launch.chrome.args";
    /**
     * The --window-position Chrome argument, default is "0,0".
     */
    String BROWSER_LAUNCH_WINDOW_POSITION = "browser.launch.window.position";
    /**
     * The page load strategy, default is "none".
     */
    String BROWSER_LAUNCH_PAGE_LOAD_STRATEGY = "browser.launch.page.load.strategy";
    /**
     * Whether to add the --throwExceptionOnScriptError Chrome argument, default is true.
     *
     * Note: this is a Selenium capability, not a Chrome switch, so it is no longer emitted on
     * the Chrome command line; the value is kept for callers that build their own capabilities.
     */
    String BROWSER_LAUNCH_THROW_EXCEPTION_ON_SCRIPT_ERROR = "browser.launch.throw.exception.on.script.error";
    /**
     * The --user-agent Chrome argument, default is "" (derive a reduced user agent when
     * {@link #BROWSER_LAUNCH_USER_AGENT_STEALTH} is enabled).
     *
     * Headless Chrome advertises itself as {@code HeadlessChrome/<version>}, a deterministic bot
     * verdict that also contradicts the Client Hints the same browser sends. A launch-time
     * --user-agent switch is the only mechanism that reaches every JavaScript scope of a session
     * (page, iframes, dedicated/shared/service workers) while leaving Sec-CH-UA* intact.
     */
    String BROWSER_LAUNCH_USER_AGENT = "browser.launch.user.agent";
    /**
     * Whether to replace the headless token in the User-Agent at launch, default is true.
     *
     * When enabled and {@link #BROWSER_LAUNCH_USER_AGENT} is empty, a reduced desktop user agent
     * is derived from the installed Chrome version (e.g. {@code Chrome/153.0.0.0}).
     */
    String BROWSER_LAUNCH_USER_AGENT_STEALTH = "browser.launch.user.agent.stealth";
    /**
     * The --disable-gpu Chrome argument, default is false so Chrome decides.
     *
     * Forcing it makes Chrome fall back to a software WebGL renderer, which is a strong
     * headless/VM tell on machines that do have a GPU.
     */
    String BROWSER_LAUNCH_DISABLE_GPU = "browser.launch.disable.gpu";
    /**
     * The --hide-scrollbars Chrome argument, default is false so Chrome decides.
     *
     * Forcing it makes {@code window.innerWidth - document.documentElement.clientWidth == 0},
     * which is directly measurable from the page.
     */
    String BROWSER_LAUNCH_HIDE_SCROLLBARS = "browser.launch.hide.scrollbars";
    /**
     * The --mute-audio Chrome argument, default is false so Chrome decides.
     */
    String BROWSER_LAUNCH_MUTE_AUDIO = "browser.launch.mute.audio";
    /**
     * Whether to issue Runtime.enable on every navigation, default is false.
     *
     * Runtime.enable is the canonical CDP-leak signal used by bot detection, and the driver does
     * not need it structurally: execution context ids come from Page.createIsolatedWorld,
     * Runtime.evaluate works without it, and no Runtime.* event is consumed anywhere in the
     * library. Set it to true only when relying on Runtime.consoleAPICalled,
     * Runtime.exceptionThrown or Runtime.executionContextCreated.
     */
    String BROWSER_LAUNCH_RUNTIME_ENABLE = "browser.launch.runtime.enable";
    /**
     * Whether to register the page-world script once per target instead of once per navigation,
     * default is true.
     */
    String BROWSER_LAUNCH_REGISTER_SCRIPT_ONCE = "browser.launch.register.script.once";
    String POLLING_DRIVER_TIMEOUT = "polling.driver.timeout";

    ///////////////////////////////////////////////////////////////////////////
    // Proxy
    ///

    String PROXY_POOL_MANAGER_CLASS = "proxy.pool.manager.class";
    String PROXY_LOADER_CLASS = "proxy.loader.class";
    String PROXY_PARSER_CLASS = "proxy.parser.class";
    String PROXY_MAX_FETCH_SUCCESS = "proxy.max.fetch.success";
    String PROXY_MAX_ALLOWED_PROXY_ABSENCE = "proxy.max.allowed.proxy.absence";
    String PROXY_POOL_CAPACITY = "proxy.pool.size";
    String PROXY_POOL_POLLING_TIMEOUT = "proxy.pool.polling.interval";
    String PROXY_IDLE_TIMEOUT = "proxy.idle.timeout";

    /**
     * The key used to retrieve a proxy rotation URL. Each time the URL is accessed, a new set of proxy IPs will be returned.
     * */
    String PROXY_ROTATION_URL = "proxy.rotation.url";

    ///////////////////////////////////////////////////////////////////////////
    // Network

    String HTTP_TIMEOUT = "http.timeout";
    String HTTP_FETCH_MAX_RETRY = "http.fetch.max.retry";

    ///////////////////////////////////////////////////////////////////////////
    // Parse phrase

    String PARSE_TIMEOUT = "parser.timeout";
    String PARSE_MAX_URL_LENGTH = "parse.max.url.length";
    String PARSE_MIN_ANCHOR_LENGTH = "parse.min.anchor.length";
    String PARSE_MAX_ANCHOR_LENGTH = "parse.max.anchor.length";
    String PARSE_SUPPORT_ALL_CHARSETS = "parser.support.all.charsets";
    String PARSE_DEFAULT_ENCODING = "parser.character.encoding.default";

    ///////////////////////////////////////////////////////////////////////////
    // LLM
    String LLM_PROVIDER = "llm.provider";
    String LLM_NAME = "llm.name";
    String LLM_API_KEY = "llm.apiKey";
    String LLM_TEMPERATURE = "llm.temperature";
    String LLM_TOP_P = "llm.top.p";
    String LLM_MAX_OUTPUT_TOKENS = "llm.max.output.tokens";
    String LLM_STOP_SEQUENCES = "llm.stop.sequences";
    String LLM_REASONING_EFFORT = "llm.reasoning.effort";
    String LLM_REASONING_BUDGET_TOKENS = "llm.reasoning.budget.tokens";
    /**
     * Comma-separated list of provider names to block (e.g. "openai,zhipu,minimax").
     * Denied providers are excluded from auto-detection and rejected on explicit creation.
     * Provider names match the canonical names: openai, openrouter, anthropic, gemini,
     * groq, together, mistral, deepseek, zhipu, moonshot, minimax, volcengine, etc.
     */
    String LLM_PROVIDER_DENY_LIST = "llm.provider.deny.list";
    /**
     * Behavior when more than one provider has a usable API key and
     * {@link #LLM_PROVIDER} is not set.
     *
     * <ul>
     *   <li>{@code priority} (default): the first provider in the registry order is used</li>
     *   <li>{@code error}: fail with a clear message listing the configured providers</li>
     * </ul>
     */
    String LLM_PROVIDER_MULTI_KEY_POLICY = "llm.provider.multi-key-policy";
    /**
     * Override the URL pointing to LLM configuration documentation.
     * Default: https://github.com/platonai/Browser4base/blob/main/docs/config/llm/llm-config.md
     */
    String LLM_DOCUMENT_PATH = "llm.document.path";
    /**
     * Override the one-time developer guide message shown when the LLM is not configured.
     * Set to an empty string to suppress. If not set, a built-in default guide is used.
     */
    String LLM_DEVELOPER_GUIDE = "llm.developer.guide";
    /**
     * Override the short "LLM not configured" message logged on repeated checks.
     * Default: "The LLM is not configured, the LLM feature is disabled. See docs/config/llm/llm-config.md for more details."
     */
    String LLM_NOT_CONFIGURED_MESSAGE = "llm.not.configured.message";
    /**
     * Path to an external providers.json file that overrides the built-in provider list.
     * When set and pointing to a valid JSON file, this file is used instead of the
     * classpath resource ({@code /ai/platon/pulsar/external/providers.json}).
     * Useful for updating default models without recompiling.
     */
    String LLM_PROVIDER_CONFIG_PATH = "llm.provider.config.path";

    ///////////////////////////////////////////////////////////////////////////
    // Other

    /**
     * Create default data collectors or not
     * */
    String CRAWL_ENABLE_DEFAULT_DATA_COLLECTORS = "crawl.enable.default.data.collectors";
    /**
     * Create default data collectors or not
     * */
    String CRAWL_SMART_RETRY = "crawl.smart.retry";
    /**
     * The size of global page cache
     * */
    String GLOBAL_PAGE_CACHE_SIZE = "global.page.cache.size";
    /**
     * The size of global document cache
     * */
    String GLOBAL_DOCUMENT_CACHE_SIZE = "global.document.cache.size";

    // H2
    String H2_SESSION_FACTORY_CLASS = "h2.sessionFactory";

    String SCENT_EXTRACT_TABULATE_CELL_TYPE = "scent.extract.tabulate.cell.type";

    /// /////////////////////////////////////////////////////
    // Distributed

    /**
     * The node id. The node id **HAS TO** be specified as a JVM System variable or a Environment variable.
     * */
    String APP_NODE_ID = "app.node.id";
}
