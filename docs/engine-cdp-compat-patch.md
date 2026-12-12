# Engine CDP Compatibility Patches

How an engine that speaks CDP *almost* correctly gets its defects repaired — without those
repairs leaking into the shared protocol decoder, the driver, the DOM scripts, or any other
engine.

> Rule of thumb: if a behavior only exists because one engine is broken, it belongs to that
> engine's patch package — never to the core.

## 1. Why

A non-Chromium engine may speak CDP and still deviate from it:

| Defect | What breaks without a repair |
|--------|------------------------------|
| `Network.requestWillBeSent` omits schema-required `request` fields (`initialPriority`, `referrerPolicy`) | the shared decoder rejects the whole event; network-idle waits, response headers and request tracing silently lose the data |
| `Runtime.callFunctionOn` compiles the function in the *main* realm while `objectId` belongs to an iframe | a DOM script gated on `this instanceof HTMLElement` skips its body: the command returns success and nothing happens |

Fixing those in `EventDispatcher`, in `ChromeDevToolsImpl` or in `resources/js/*.js` would ship
the workaround to every Chromium user, and would have to be found later by grepping for engine
names. The patch mechanism gives such a fix its own home, its own owner, and a single place where
it is applied.

## 2. Layering

```text
core (pulsar-browser)                        engine plugin (own jar)
──────────────────────────────────           ──────────────────────────────────────
CdpPatch                 contract            ai.platon.pulsar.chrome.compat.patch.<engine>
CdpCommandPatch          outbound frame        <Engine>CdpCommandPatch
CdpEventPatch            inbound frame         <Engine>CdpEventPatch
CdpPatchProvider         SPI                 <Engine>CdpPatchProvider
CdpPatchRegistry         lookup by engine id  META-INF/services/...CdpPatchProvider
CdpPatchTransport        the one application point
```

- **Contracts live in core** (`ai.platon.pulsar.chrome.compat.patch`), because the transport and
  the DevTools client must be able to apply a patch without knowing who wrote it.
- **Implementations live in the engine's package** (`...compat.patch.<engine>`), inside the
  engine's own artifact, because only that artifact knows which engine version has which defect.
- **Core never imports an engine package, and never contains an engine name or an
  `if (engine == "...")` branch.** The only link between the two sides is the `META-INF/services`
  file in the plugin jar.

This mirrors `BrowserEngineProvider` (issue #19) and `ChromeServiceProvider` (issue #20): the
base declares a capability, the plugin supplies it, and the caller resolves by id.

## 3. Contract

| Type | Responsibility |
|------|----------------|
| `CdpCommandPatch` | Rewrites one outbound (JVM → engine) raw command frame |
| `CdpEventPatch` | Rewrites one inbound (engine → JVM) raw event frame |
| `CdpPatch` | One engine's pair of repairs; either half defaults to identity |
| `CdpPatchProvider` | `engineId` + `createPatch()`; contributed through `ServiceLoader` |
| `CdpPatchRegistry` | `patchFor(engineId)`, `register(provider)`, `decorate(transport, engineId)`, `transportFactoryFor(engineId, delegate)` |
| `CdpPatchTransport` | `Transport` decorator: `send` applies the command patch, the message handler applies the event patch |

Every patch obeys four rules:

1. **Pure** — a `String -> String` function; no I/O, no state that changes the answer.
2. **Total** — a frame it does not understand is returned unchanged. Never throw, never return an
   empty string, never return invalid JSON for a valid JSON input.
3. **Idempotent** — patching twice equals patching once.
4. **Routing-preserving** — the routing envelope survives: `id` and `sessionId` must come back
   unchanged, and `params` is where a repair belongs. `id` correlates a response with its request
   and `sessionId` decides which tab of a multiplexed socket owns the frame; a patch is applied
   *before* the multiplexer routes, so a rewritten `sessionId` would deliver the frame nowhere.
   The **one** routing field a command patch may rewrite is `method` — an engine may need a
   different command name, and a request is correlated by `id` alone. In the inbound direction
   `method` must be preserved too, because the event dispatcher selects a listener by it.

Both sides enforce them:

- **At registration** — `CdpPatchRegistry.patchFor` builds the patch once and runs
  `CdpFrameContract.verifyCommand` / `verifyEvent` over ordinary samples (a plain request, a
  session-scoped request, a browser event, a session event). A half that throws, returns an
  empty/invalid frame, changes `id`/`sessionId` (or `method`, inbound) or is not idempotent is
  logged and replaced with its identity patch; the other half stays active, and when both halves
  fall the engine runs with `CdpPatch.NONE`. A defective repair can therefore never take a session
  down. Idempotency here is a **build-time sampling** guarantee, not a runtime one: the frame
  boundary checks only cheap invariants (`id`/`sessionId`/`method`, valid JSON), so a patch whose
  idempotency depends on payload details is still the author's responsibility.
- **Per frame** — `CdpPatchTransport` only inspects a frame the patch actually changed, compares
  `id`/`sessionId` (plus `method` inbound) against the original, and drops the rewrite (forwarding
  the raw frame) when they differ. The first violation is logged with its cause, later ones go to
  debug with the CDP method name, so a chatty defect cannot flood the log.

## 4. The single application point

A `Transport` is the last boundary every CDP frame crosses, for every path:

```text
PulsarBrowserLauncher.createChromeLauncher
    └─► ChromeLauncher.chromeService(port) ──► ChromeImpl  (launch path)
                            ┌── ChromeImpl        (HTTP discovery, per-page sockets)
createTransport / factory ──┤
                            ├── CdpWsRpc          (browser-socket discovery)
                            ├── CdpConnectionMux  (single-socket, flattened sessions)
                            └── ChromeDevToolsImpl (never sees a patch, only frames)
```

So the patch is painted onto the socket once, and everything above it is covered with no extra
hooks. Concretely:

- `ChromeServiceProviders.create(endpoint, settings)` resolves
  `CdpPatchRegistry.transportFactoryFor(settings.engineId)` **once**, and hands that factory to
  the provider (`create(endpoint, settings, transportFactory)`);
- `PulsarBrowserLauncher.createChromeLauncher` resolves it once too and passes it to
  `ChromeLauncher`, whose `chromeService(port)` builds `ChromeImpl` with it — a **launched** engine
  is patched exactly like an attached one;
- `ChromeImpl`, `WebSocketChromeImpl` and `CdpWsRpc` open every socket through the factory they
  were given — they take a `TransportFactory` that defaults to `KtorTransportFactory`;
- `ChromeDevToolsImpl`, `EventDispatcher` and the DOM scripts contain **no** patch logic.

An application that builds its own `ChromeLauncher` (rather than going through
`PulsarBrowserLauncher`) has to resolve the factory itself — the launcher's last constructor
argument is the seam:

```kotlin
val launcher = ChromeLauncher(
    userDataDir = browserId.userDataDir,
    options = launcherOptions,
    transportFactory = CdpPatchRegistry.transportFactoryFor(launcherOptions.settings.engineId),
)
```

For caller-supplied sockets (`createDevToolsService`, `createCdpSessionFactory`), use the
engine-aware overload:

```kotlin
val transport = createTransport(uri, engineId)                       // patched when registered
// or, for a socket you built yourself:
val patched = CdpPatchRegistry.decorate(myTransport, engineId)       // same instance when unpatched
```

## 5. Zero behavior change

An engine with no registered patch — which is every Chromium build — is on the historical path,
literally:

- `CdpPatchRegistry.patchFor(engineId)` answers `CdpPatch.NONE`;
- `decorate(transport, engineId)` returns **the argument instance**, not a wrapper;
- `transportFactoryFor(engineId)` returns **the delegate factory instance**, not a wrapper.

No allocation, no extra frame copy, no changed socket. A blank or unknown engine id resolves to
`CdpPatch.NONE` as well: an unknown engine is not an error here, it simply gets no repairs.

Patches are never stacked: `decorate` and the patch-wrapping factory pass an already decorated
transport through, so a caller that decorated its own socket and then went through
`createTransport(uri, engineId, factory)` still gets exactly one repair per frame. That also means
the `factory` passed to `createTransport(uri, engineId, factory)` must be a **raw** factory — a
patch-wrapping one only wastes a layer.

One caveat on `CdpPatch.isIdentity`: it is a reference comparison, so a patch whose half is
`CdpCommandPatch { it }` is an identity *lambda* rather than `CdpCommandPatch.NONE` and is still
wrapped. Frames come back unchanged, so nothing breaks — but a half the engine does not need should
simply be left un-overridden (the interface default is already `NONE`).

## 6. Adding a patch for a new engine

Say the engine is `moli`. Three steps, all inside that engine's plugin artifact:

**1. Write the repairs** — one class per defect, in `...compat.patch.moli`:

```kotlin
package ai.platon.pulsar.chrome.compat.patch.moli

/** moli compiles callFunctionOn in the main realm; test the guard in the element's own realm. */
object MoliCdpCommandPatch : CdpCommandPatch {
    private const val GUARD = "this instanceof HTMLElement"
    private const val REALM_AWARE =
        "(this && this.ownerDocument && this.ownerDocument.defaultView && " +
            "this instanceof this.ownerDocument.defaultView.HTMLElement)"

    override fun patchCommand(command: String): String =
        if (command.contains(GUARD)) command.replace(GUARD, REALM_AWARE) else command
}

/** moli omits Network.requestWillBeSent.request.initialPriority. */
object MoliCdpEventPatch : CdpEventPatch {
    private const val EVENT = "Network.requestWillBeSent"
    private val MAPPER = ObjectMapper()

    override fun patchEvent(event: String): String {
        // Match on `method` inside the frame first: a naive substring replace would also hit a
        // response or an unrelated frame that merely carries the same text in its payload.
        val node = runCatching { MAPPER.readTree(event) }.getOrNull() ?: return event
        if (node.path("method").asText() != EVENT) return event
        val request = node.path("params").path("request") as? ObjectNode ?: return event
        if (!request.has("initialPriority")) request.put("initialPriority", "Medium")
        return MAPPER.writeValueAsString(node)
    }
}
```

(Omitted imports: `com.fasterxml.jackson.databind.ObjectMapper`,
`com.fasterxml.jackson.databind.node.ObjectNode`, and the two contract types from
`ai.platon.pulsar.chrome.compat.patch`.)

A real implementation rewrites only the fields it knows are missing and leaves everything else
untouched; the snippets above show the shape, not production-grade frame handling.

**2. Assemble the engine patch and its provider:**

```kotlin
class MoliCdpPatchProvider : CdpPatchProvider {
    override val engineId: String = "moli"

    override fun createPatch(): CdpPatch = object : CdpPatch {
        override val commandPatch: CdpCommandPatch = MoliCdpCommandPatch
        override val eventPatch: CdpEventPatch = MoliCdpEventPatch
    }
}
```

**3. Register it** with `META-INF/services/ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider`:

```text
ai.platon.pulsar.chrome.compat.patch.moli.MoliCdpPatchProvider
```

Nothing else changes: no base class is modified, no module dependency is added, and the engine's
`BrowserEngineProvider` (issue #19) / `ChromeServiceProvider` (issue #20) keep working as before.
The patch activates as soon as the plugin jar is on the classpath **and** the engine is selected
(`browser.engine=moli`).

Programmatic registration exists for tests and Spring wiring:

```kotlin
CdpPatchRegistry.register(MoliCdpPatchProvider())
```

## 7. Constraints

- **No engine branch in core.** `pulsar-common`, the `pulsar-browser` core classes and the CDP
  driver must not contain an engine name literal or an `if (engine == ...)` branch. The only
  engine-to-behavior mapping is a registry lookup.
- **No engine name in the base's `META-INF/services`.** Engine providers register themselves from
  their own jar; the base ships no patch.
- **No shared-code change for an engine defect.** If the fix would also change Chromium, it is not
  a patch — it is a protocol/behavior discussion, and it belongs in its own issue.
- **Do not patch payload data into existence.** Fields with a neutral default may be filled
  (`initialPriority = "Medium"`); invented `url` / `method` / `headers` values would make a broken
  frame look valid and hide real failures.
- **Do not touch the routing envelope.** `id` and `sessionId` survive every patch, in both
  directions — the contract check at registration and at the transport boundary rejects a rewrite
  that changes them, so a patch that "works" locally by renumbering requests will simply be
  disabled. The single exception is `method` **outbound**: an engine may need a different command
  name, and the request is still correlated by `id`. An inbound `method` rewrite is rejected.

## 8. Tests

- `CdpPatchTransportTest` — both directions, untouched frames, lifecycle delegation, a throwing
  patch forwarding the raw frame, a routing-breaking / invalid-JSON result being discarded, an
  outbound `sessionId` rewrite rejected while an outbound `method` rewrite goes through.
- `CdpPatchRegistryTest` — unknown/blank engine keeps the same transport and factory instances,
  registration and replacement, broken provider degradation, contract self-check (outbound
  `sessionId`, inbound `method`, invalid JSON, idempotency), per-half degradation, `ServiceLoader`
  discovery through a packaged `META-INF/services` file.
- `EnginePatchWiringTest` — `ChromeServiceProviders.create` hands the wrapping factory to a
  patched engine and the plain factory to Chromium; the convenience overload never drops it.
- `PulsarBrowserLauncherPatchTest` — the launch path (`createChromeLauncher` → `chromeService`)
  carries the same patch, and Chromium's launch path keeps the plain factory.

Run them with:

```bash
./mvnw test -pl pulsar-core/pulsar-browser
```
