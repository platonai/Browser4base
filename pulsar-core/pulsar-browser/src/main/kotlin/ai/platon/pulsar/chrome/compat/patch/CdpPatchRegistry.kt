package ai.platon.pulsar.chrome.compat.patch

import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.getLogger
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves an engine id to the CDP compatibility patch that engine's plugin contributed.
 *
 * This is the only engine-to-patch mapping in the base, and it is a lookup — never an
 * `if (engine == "...")` branch. Providers arrive through [ServiceLoader], through
 * [register] (tests, Spring, programmatic plugins), and are deduplicated by
 * [CdpPatchProvider.engineId]. Nothing is registered for Chromium, so the default path resolves
 * to [CdpPatch.NONE] and stays byte-for-byte unchanged.
 */
object CdpPatchRegistry {
    private val logger = getLogger(CdpPatchRegistry::class)

    private val providers = ConcurrentHashMap<String, CdpPatchProvider>()
    private val patches = ConcurrentHashMap<String, CdpPatch>()
    private val loadedFromServiceLoader = AtomicBoolean()

    /**
     * Register [provider].
     *
     * A second registration for one engine id is allowed — a product override or a test double
     * must be able to replace a plugin's patch — but it is never silent: replacing an id with a
     * different class is logged.
     *
     * @return `true` when an existing registration for the same id was replaced.
     * @throws IllegalArgumentException when the engine id is blank or not a legal engine id.
     */
    @JvmStatic
    @Synchronized
    fun register(provider: CdpPatchProvider): Boolean {
        // Same engine-id grammar as the browser engine registry: EnginePaths owns the rule.
        val id = EnginePaths.normalizeEngineId(provider.engineId)

        val existing = providers.put(id, provider)
        // The cached patch was built by the previous provider.
        patches.remove(id)

        if (existing != null && existing.javaClass != provider.javaClass) {
            logger.warn(
                "CDP patch for engine '{}' is registered twice: {} replaces {}",
                id, provider.javaClass.name, existing.javaClass.name
            )
        }
        return existing != null
    }

    /**
     * The patch for [engineId], or [CdpPatch.NONE] when the id is blank, unknown, or its provider
     * failed to build a contract-abiding patch. This method never throws: an engine without a
     * working patch has to stay usable, it simply gets no repairs.
     *
     * The patch is built once and then verified against [CdpFrameContract] (pure, total,
     * idempotent, routing fields preserved). The two halves are verified separately, so a
     * defective inbound repair does not cost the engine its outbound repair and vice versa; only
     * the offending half is replaced with its identity patch, and the warning names it.
     */
    @JvmStatic
    fun patchFor(engineId: String?): CdpPatch {
        ensureServiceLoaderLoaded()
        val id = normalize(engineId)
        if (id.isEmpty() || !providers.containsKey(id)) {
            return CdpPatch.NONE
        }
        return patches.computeIfAbsent(id) {
            val provider = providers[id] ?: return@computeIfAbsent CdpPatch.NONE
            val built = runCatching { provider.createPatch() }
                .onFailure { logger.warn("Failed to build the CDP patch for engine '{}'", id, it) }
                .getOrDefault(CdpPatch.NONE)

            val commandViolation = CdpFrameContract.verifyCommand(built.commandPatch)
            val eventViolation = CdpFrameContract.verifyEvent(built.eventPatch)
            if (commandViolation == null && eventViolation == null) {
                return@computeIfAbsent built
            }

            if (commandViolation != null) {
                logger.warn(
                    "The outbound CDP patch of engine '{}' violates the patch contract ({}) and is disabled",
                    id, commandViolation
                )
            }
            if (eventViolation != null) {
                logger.warn(
                    "The inbound CDP patch of engine '{}' violates the patch contract ({}) and is disabled",
                    id, eventViolation
                )
            }

            val commandPatch = if (commandViolation == null) built.commandPatch else CdpCommandPatch.NONE
            val eventPatch = if (eventViolation == null) built.eventPatch else CdpEventPatch.NONE
            if (commandPatch === CdpCommandPatch.NONE && eventPatch === CdpEventPatch.NONE) {
                return@computeIfAbsent CdpPatch.NONE
            }
            object : CdpPatch {
                override val commandPatch: CdpCommandPatch = commandPatch
                override val eventPatch: CdpEventPatch = eventPatch
            }
        }
    }

    /** The engine ids that contributed a patch. */
    @JvmStatic
    fun registeredEngineIds(): Set<String> {
        ensureServiceLoaderLoaded()
        return providers.keys.toSortedSet()
    }

    /**
     * Wrap [transport] with [engineId]'s patch.
     *
     * The argument itself is returned when the engine has no patch, so an unpatched engine — in
     * particular Chromium — keeps the exact transport instance it would have had before this
     * mechanism existed. A transport that already carries a patch is returned as is: patches are
     * never stacked, so a caller that decorated its own socket cannot end up applying two repairs
     * to one frame.
     */
    @JvmStatic
    fun decorate(transport: Transport, engineId: String?): Transport {
        if (transport is CdpPatchTransport) {
            return transport
        }
        val patch = patchFor(engineId)
        return if (patch.isIdentity) transport else CdpPatchTransport(transport, patch)
    }

    /**
     * [delegate] when [engineId] has no patch, otherwise a factory that wraps every transport it
     * creates with that patch.
     *
     * Engines are resolved once per service creation, so the returned factory is what the classes
     * that open CDP sockets receive; they never look at an engine id themselves.
     */
    @JvmStatic
    fun transportFactoryFor(
        engineId: String?,
        delegate: TransportFactory = KtorTransportFactory,
    ): TransportFactory {
        val patch = patchFor(engineId)
        return if (patch.isIdentity) delegate else CdpPatchTransportFactory(delegate, patch)
    }

    /** Re-run [ServiceLoader] discovery. Programmatic registrations are kept. */
    @JvmStatic
    @Synchronized
    fun reload() {
        loadedFromServiceLoader.set(false)
        patches.clear()
        ensureServiceLoaderLoaded()
    }

    /** Test hook: drop every registration. */
    @JvmStatic
    @Synchronized
    fun reset() {
        providers.clear()
        patches.clear()
        loadedFromServiceLoader.set(false)
    }

    private fun ensureServiceLoaderLoaded() {
        if (!loadedFromServiceLoader.compareAndSet(false, true)) {
            return
        }
        runCatching {
            ServiceLoader.load(CdpPatchProvider::class.java).forEach { provider ->
                runCatching { register(provider) }
                    .onFailure { logger.warn("Failed to register a CDP patch provider", it) }
            }
        }.onFailure {
            // A broken provider resource must not break the engines that need no patch.
            logger.warn("Failed to load CDP patch providers from the classpath", it)
        }
    }

    /**
     * Normalize an engine id leniently: a blank or illegal id is not an error here, it simply
     * cannot name a registered engine and resolves to [CdpPatch.NONE]. Registration is the strict
     * side and uses [EnginePaths.normalizeEngineId] directly.
     */
    private fun normalize(engineId: String?): String {
        val id = engineId?.trim()?.lowercase().orEmpty()
        if (id.isEmpty()) {
            return ""
        }
        return runCatching { EnginePaths.normalizeEngineId(id) }.getOrDefault("")
    }
}
