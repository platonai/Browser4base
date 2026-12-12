# Spec — Engine defect fixes isolated as CDP patches

- Builds on: issue #19 (`BrowserEngineProvider` / `BrowserEngineRegistry`), issue #20
  (`TransportFactory`, `ChromeServiceProvider`, `CdpSessionFactory`)
- Reference: Browser4-4.17 `ai.platon.pulsar.browser.compat.patch.<engine>` and
  `docs/browser-kernel-support.md` §2 "CDP 事件容错 / CDP 命令容错"

## 1. Problem

A non-Chromium engine that speaks CDP still deviates from it: it may omit schema-required
event fields, or compile `Runtime.callFunctionOn` in the page's main realm while the
`objectId` belongs to an iframe. Those deviations are **engine defects**, not Chromium
behavior, so fixing them in the shared decoder, in `ChromeDevToolsImpl` or in the DOM scripts
means the workaround ships to every Chromium user and has to be found by grepping for engine
names later.

Today the base has no place to put such a fix: there is no contract for "rewrite one engine's
CDP frames", and no seam where a patch could be applied without editing the core driver.

## 2. Goal

1. A contract package `ai.platon.pulsar.chrome.compat.patch` defines outbound command
   rewriting and inbound event rewriting.
2. Engine-specific implementations live under
   `ai.platon.pulsar.chrome.compat.patch.<engine>` and are contributed by an engine plugin,
   not by the core.
3. Patches are pluggable: discovered through `ServiceLoader`, registerable programmatically,
   deduplicated by engine id.
4. There is exactly **one** application point in the transport chain, so a patch reaches every
   CDP path (single socket, per-page socket, multiplexer, session channels).
5. Unknown engine, or an engine without a registered patch, is a strict no-op: the transport is
   not wrapped at all.
6. Chromium's default path is byte-for-byte unchanged.
7. Neither the core nor the CDP driver contains an `if (engine == ...)` branch, or any engine
   name string.

## 3. Requirements

### 3.1 Contracts (`ai.platon.pulsar.chrome.compat.patch`)

- `CdpCommandPatch` — outbound (JVM → engine) rewriting of one raw CDP command frame.
  `patchCommand(command): String`; identity must be returned for frames it does not
  understand.
- `CdpEventPatch` — inbound (engine → JVM) rewriting of one raw CDP event frame;
  `patchEvent(event): String`; same totality rule.
- `CdpPatch` — the engine's aggregate: `commandPatch` + `eventPatch`, both defaulting to
  identity; `CdpPatch.NONE` is the no-op singleton.
- `CdpPatchProvider` — SPI: `engineId` (stable, lower-case) + `createPatch(): CdpPatch`.
- Contract rules, documented on the interfaces:
  - a patch is a pure `String -> String` function: no I/O, no state that changes the result;
  - it must be **total** (return the input unchanged for unknown frames, never an empty string or
    invalid JSON for a valid JSON input) and **idempotent**;
  - it may rewrite `params`, and `method` in the **outbound** direction only; `id` and
    `sessionId` must survive in both directions, because the patch runs before the dispatcher
    correlates responses (by `id`) and before the multiplexer routes on `sessionId`, while an
    inbound `method` selects the listener.
- Enforcement lives in `CdpFrameContract` and is used from both sides:
  - **at registration** — `commandPatch` and `eventPatch` are verified **separately** against
    command/event samples (throw, empty/invalid frame, `id`/`sessionId` change, inbound `method`
    change, non-idempotency); the offending half is degraded to its identity patch, the other half
    stays active, and the warning names the half;
  - **per frame** — `CdpPatchTransport` only inspects a frame the patch actually changed, drops the
    rewrite when `id`/`sessionId` (or `method` inbound) moved, and logs the first violation with
    its cause while later ones go to debug.

### 3.2 Registry and application point

- `CdpPatchRegistry`:
  - `register(provider)` — programmatic registration, newest registration wins for one id,
    logged when a different class replaces an id;
  - `patchFor(engineId)` — `CdpPatch.NONE` for blank or unknown ids;
  - `registeredEngineIds()`, `reload()`, `reset()`;
  - `decorate(transport, engineId)` — returns the argument transport itself when the engine has
    no patch;
  - `transportFactoryFor(engineId, delegate = KtorTransportFactory)` — returns the delegate
    factory itself when the engine has no patch, else a factory that wraps every transport it
    creates.
- `CdpPatchTransport` — the one decorator: `send` applies `commandPatch`, the message handler
  applies `eventPatch`, connection lifecycle delegates unchanged. A patch that throws must not
  kill the session: the offending frame is forwarded unmodified and the failure is logged once.
- Discovery: `META-INF/services/ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider`; a broken
  provider must never break the built-in path.

### 3.3 Wiring (no engine names in core)

- `BrowserSettings.engineId` — the resolved engine id (`chrome` when unset).
- `ChromeServiceProviders.create(endpoint, settings)` resolves the engine's transport factory
  once and passes it to the provider:
  `create(endpoint, settings, transportFactory)` is the single abstract method of
  `ChromeServiceProvider` (the two-argument form is a default that delegates to it, so a plugin
  provider can never silently drop the factory).
- **Launch path** — `PulsarBrowserLauncher.createChromeLauncher` resolves the same factory and
  hands it to `ChromeLauncher`, whose single `chromeService(port)` seam builds `ChromeImpl` with
  it. A launched engine is patched exactly like an attached one.
- `ChromeImpl`, `WebSocketChromeImpl`, `CdpWsRpc` accept a `TransportFactory` defaulting to
  `KtorTransportFactory`, and create every socket through it. The DevTools client is untouched:
  decorating the transport covers commands and events for both the plain and the muxed path.
- Plugin-facing seam for caller-supplied transports:
  `createTransport(uri, engineId, factory)` and `CdpPatchRegistry.decorate(transport, engineId)`.
  Patches are never stacked: an already decorated transport is passed through, and the `factory`
  argument must create raw transports.

### 3.4 Engine implementation convention

- Package: `ai.platon.pulsar.chrome.compat.patch.<engine>` (e.g. `...patch.moli`).
- One class per defect, named after the defect surface (`<Engine>CdpCommandPatch`,
  `<Engine>CdpEventPatch`), plus one `<Engine>CdpPatchProvider` that assembles them.
- The engine's package must not be imported by `pulsar-common`, `pulsar-browser` core classes or
  the driver; the only link is the SPI file in the engine's own jar.

## 4. Acceptance criteria

- A registered patch rewrites outbound commands and inbound events for that engine only.
- `CdpPatchRegistry.decorate` / `transportFactoryFor` return the argument instance unchanged for
  an unknown engine and for an engine without a registered patch.
- `ChromeServiceProviders.create` hands the engine's patched factory to the provider; with no
  patch registered the delegate factory is passed through unchanged.
- `PulsarBrowserLauncher.createChromeLauncher` → `ChromeLauncher.chromeService` carries the same
  factory, so the launch path is patched too; Chromium's launch path keeps the plain factory.
- A patch that rewrites `id` / `method` / `sessionId`, returns invalid JSON, throws, or is not
  idempotent is rejected: the engine runs unpatched and the violation is logged.
- `ServiceLoader` discovery works from a packaged `META-INF/services` file.
- Chromium tests (`CdpServiceFactoryTest`, `CdpConnectionMuxTest`) keep passing unchanged.
- `./mvnw test -pl pulsar-core/pulsar-browser` passes.

## 5. Out of scope

- Shipping a concrete engine patch (moli / lightpanda) in this repository — the plugin jars own
  their patches; this change delivers the contract, the registry and the seam.
- Changing CDP protocol types or the `Transport` / `ChromeService` contracts.
- Any package-management or module-layout refactoring.
