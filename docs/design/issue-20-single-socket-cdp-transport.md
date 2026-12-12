# Design: Single-Socket CDP Transport for Non-Chromium Engines

- Issue: [#20](https://github.com/platonai/Browser4base/issues/20)
- Type: Design proposal (no implementation in this document)
- Modules: `pulsar-browser`, `pulsar-common`, `pulsar-protocol`, `pulsar-skeleton`
- Related: [#19](https://github.com/platonai/Browser4base/issues/19) — both issues share the
  `BrowserEngineProvider` SPI proposed there.

## 1. Problem and Current State

`pulsar-browser` can only drive a CDP server that speaks Chromium's discovery protocol. An
engine whose CDP is otherwise compatible but which exposes a single browser-level WebSocket
cannot be driven, even though `Target.*`, `Page.*`, and `Runtime.*` work.

Lightpanda (`lightpanda serve`, 1.1.0-nightly.13032) is the concrete case:

| Endpoint | Result |
|---|---|
| `GET /json/version` | 200 |
| `GET /json/list` | `[]` |
| `PUT /json/new` | **404** |
| `ws://host:port/` | 101 (the only socket) |
| `ws://host:port/devtools/page/<targetId>` | **404** |
| `ws://host:port/devtools/browser/<browserContextId>` | **404** |

Verified protocol facts:

- `Target.createTarget` / `Target.attachToTarget(flatten=true)` / `Page.navigate` /
  `Runtime.evaluate` work over the root socket.
- Page commands must carry the `sessionId` returned by `Target.attachToTarget`.
- Targets are **connection-scoped**: a target created on connection A cannot be attached from
  connection B (`-31998 BrowserContextNotLoaded`). Multiple pages on one connection work.
- `Target.createBrowserContext` yields exactly one context; this is not what blocks us.

### Where the base library blocks it

1. `ChromeImpl` (`chrome/protocol/transport/DevToolsEventListener.kt`) uses HTTP discovery
   (`GET /json/list`, `PUT /json/new`). Both are 404 on lightpanda.
2. `WebSocketChromeImpl` (`chrome/protocol/transport/WebSocketChromeImpl.kt`) lists and creates
   targets over the root socket, but `createDevTools0` opens a **second** socket per tab at
   `ws://{host}:{port}/devtools/page/{targetId}` via the hardcoded
   `Companion.pageWebSocketUrl`, which is also 404.
3. `ChromeDevToolsImpl` (`chrome/protocol/transport/ChromeDevToolsImpl.kt`) takes
   `(browserTransport, pageTransport, config)` and has no `Target.attachToTarget` /
   `sessionId` routing, so it cannot use one socket for both roles.
4. `KtorTransport` and `ChromeDevToolsImpl` are `internal`. The only public construction helper
   is `createDevToolsService(browserLevelTransport, pageLevelTransport, config)` in
   `chrome/ChromeServices.kt`, and a caller still has no public way to create a real
   `Transport`.

### Current workaround and why it is fragile

Browser4 4.17 implements option A by reflection in the `browser4-browser-lightpanda` plugin: it
keeps one root socket per target and constructs `ChromeDevToolsImpl` over a browser-level
`Transport` plus a session-scoped `Transport` that injects `sessionId`. It works end-to-end,
but it depends on `internal` classes (`KtorTransport`, `ChromeDevToolsImpl`) keeping their exact
names and shapes. Any refactor of those internals breaks the engine silently at runtime.

The same work also exposed a version-skew hazard: plugin code compiled against an older
`pulsar-bom` saw `PulsarBrowser`'s second constructor parameter change from `RemoteChrome` to
`ChromeService`. Any public API introduced here must be treated as a stable contract.

## 2. Goals and Non-Goals

Goals:

1. A plugin can create a CDP devtools session over transports it supplies, using public API only.
2. A non-Chromium engine exposing a single browser-level WebSocket can be driven without
   `internal` or reflection access.
3. Existing Chromium behavior (HTTP discovery plus per-page sockets) is unchanged.
4. Selection is capability-based (`cdpTransport`), not engine-name-based.
5. One browser connection can host multiple tab sessions without request-id collisions and
   without violating connection-scoped targets.

Non-goals:

- Replacing the CDP protocol types or the `ChromeService`/`Transport` contracts.
- Emulating HTTP discovery for engines that do not serve it.
- Reconnecting a lost flattened session transparently without re-attaching. Chromium per-page
  sockets reconnect per transport; flattened sessions are connection-bound and need a new
  attach.

## 3. Options and Trade-offs

### Option A — Public construction path

Make `KtorTransport` and `ChromeDevToolsImpl` public, or expose a small public factory, so an
engine plugin can build a devtools session over caller-supplied transports.

Pros: smallest base change; immediately removes reflection; the existing lightpanda plugin can
switch to public API.

Cons: every plugin must implement `Target.attachToTarget`, `sessionId` injection, and event
filtering itself. That logic is duplicated and easy to get wrong, especially the shared
request-id space.

### Option B — Built-in single-socket mode

Teach `WebSocketChromeImpl` to attach to a target over the browser socket and route page
commands/events with the returned `sessionId`.

Pros: engines get the mode for free; one implementation of the hard parts; capability selection
is clean.

Cons: more base code; the event dispatcher needs session awareness; reconnection semantics need
care.

### Option C — A + B, staged (recommended)

1. Freeze a minimal public transport/session API (Option A) so plugins are never forced through
   reflection again.
2. Implement `BROWSER_WS_FLATTEN` as a built-in provider (Option B) so lightpanda and similar
   engines need no plugin-side protocol work.

This satisfies both acceptance criteria and keeps the refactor risk bounded: Option A is a
visibility and factory change, Option B is an additive routing mode.

## 4. Recommended Architecture

### 4.1 Capability descriptor

Add a transport mode to browser settings; never branch on engine names.

```kotlin
enum class CdpTransportMode {
    HTTP,                 // /json/* discovery + per-page WS (Chromium today)
    BROWSER_WS,           // browser WS discovery + per-page WS (current WebSocketChromeImpl)
    BROWSER_WS_FLATTEN,   // one browser WS, Target.attachToTarget(flatten=true) + sessionId
}
```

- Config key: `browser.cdp.transport` in `CapabilityTypes`, default `HTTP`.
- Optional endpoint key: `browser.cdp.endpoint` (a `ws://` URL) for attach-style flows.
- `BrowserSettings` exposes `cdpTransport` and `cdpEndpoint`.
- `BrowserEngineProvider.defaultCdpTransport` (from issue #19) supplies the default when the
  user does not configure one. The value is data, not an engine-name check.

### 4.2 Public transport and session SPI

```kotlin
// ai.platon.pulsar.chrome
interface TransportFactory {
    fun create(uri: URI): Transport
}

// Public, minimal, stable
fun createTransport(uri: URI, factory: TransportFactory = KtorTransportFactory): Transport

fun createDevToolsService(
    browserLevelTransport: Transport,
    pageLevelTransport: Transport,
    config: DevToolsConfig = DevToolsConfig(),
): ChromeDevToolsService

fun createDevToolsService(
    transport: Transport,
    targetSessionId: String,
    config: DevToolsConfig = DevToolsConfig(),
): ChromeDevToolsService

// Several tabs over one socket: attach each target with Target.attachToTarget.
interface CdpSessionFactory : AutoCloseable {
    val isOpen: Boolean
    val attachedSessionIds: Set<String>
    fun attach(targetId: String): ChromeDevToolsService
    fun detach(targetId: String)
    override fun close()
}

fun createCdpSessionFactory(
    transport: Transport,
    config: DevToolsConfig = DevToolsConfig(),
    ownsTransport: Boolean = false,
): CdpSessionFactory
```

- `KtorTransport` becomes public or stays internal behind a public `KtorTransportFactory`.
  Prefer the factory: it lets the base swap the WebSocket engine later without exposing
  implementation details.
- `ChromeDevToolsImpl` stays internal; the public factory is the contract.
- `Transport` already is public, so a plugin can supply in-memory, loopback, or custom
  transports in tests.
- The single-session `createDevToolsService(transport, sessionId, config)` overload has a
  **fixed** session id and therefore hosts exactly one tab. Several tabs need
  `createCdpSessionFactory`, whose mux calls `Target.attachToTarget(flatten = true)` per target.
- A `Transport` has one message-handler slot; the mux owns it exclusively for the lifetime of
  the client/factory. A second consumer must not be attached to the same transport.

### 4.3 Single-socket connection multiplexer

The critical subtlety: when several tab sessions share one socket, each `ChromeDevToolsImpl`
owns its own dispatcher, and `EventDispatcher.accept` currently does not look at `sessionId`.
Today request ids happen to be globally unique because `DevToolsInvocationHandler.ID_SUPPLIER`
is a static `AtomicLong`, but relying on that detail is fragile: a future change to a
per-instance id source would silently cross-complete futures between tabs. Every session
dispatcher would also see every other session's frames and log “unknown invocation”. The design
therefore separates the physical connection from the logical session channels and makes routing
explicit.

```text
KtorTransport (one socket)
        │
        ▼
CdpConnection  ── one inbound loop, raw text frames
        │
        ▼
CdpConnectionMux
  ├─ global request-id allocator (id → session)
  ├─ sessionId → session channel
  ├─ browser-level events (no sessionId) → browser channel
  └─ SessionChannel(browser) / SessionChannel(sessionId)
        │
        ├── ChromeDevToolsImpl(tab A)
        └── ChromeDevToolsImpl(tab B)
```

`SessionChannel` implements `Transport`:

- `send(message)`: delegates to the mux, which rewrites the id to a global id, records the
  owning session, and adds `sessionId` for page-level channels.
- `addMessageHandler(consumer)`: registers a consumer that receives only frames addressed to
  this channel (by global id mapping for responses, and by top-level `sessionId` for events).
- `isOpen` / `reconnect`: delegate to the underlying `CdpConnection`.

Because the mux owns one connection, targets created on it remain attachable from it, which
satisfies lightpanda's connection scoping. A second `ChromeService` instance would use a second
connection and a separate mux.

### 4.4 Session handshake

For `BROWSER_WS_FLATTEN`:

1. Open the browser-level socket and keep one `CdpConnection`.
2. Discover tabs with `Target.getTargets` (already implemented).
3. On `createDevTools(tab)`:
   - send `Target.attachToTarget { targetId, flatten: true }`,
   - read the returned `sessionId`,
   - create a `SessionChannel` for it,
   - construct `ChromeDevToolsImpl(browserChannel, sessionChannel, config)`.
4. `ChromeDevToolsImpl.sendToBrowser` already sends `Target.*` over the browser channel and
   everything else over the page channel. With a flattened session channel, page commands
   automatically carry `sessionId`.

`CdpWsRpc` (currently internal inside `WebSocketChromeImpl`) is the right primitive for the
handshake. Extract it into an internal `CdpControlRpc` used before any `ChromeDevToolsImpl`
exists; do not expose it publicly.

### 4.5 Event and response routing rules

- A frame with a top-level `id` is a response. Route it by the mux's id owner. If the owner is
  unknown, log once and drop.
- A frame with a top-level `method` and a `sessionId` is a session event. Route it to that
  session channel only.
- A frame with a top-level `method` and no `sessionId` is a browser event. Route it to the
  service's control channel (e.g. `Target.targetCreated`, `Target.detachedFromTarget`). Unlike
  today's per-tab browser connections, a single shared connection must deliver each browser
  event **once**; do not broadcast it to every tab dispatcher.
- `Target.detachedFromTarget` for a known session must close that session channel and fail its
  pending requests fast; do not wait for the 30 s read timeout.
- `EventDispatcher.serialize(id, method, params, sessionId)` already exists; the
  implementation path must actually use it for page commands.

### 4.6 ChromeService provider SPI

The `ChromeService` implementations are selected by capability and provider, not by name:

```kotlin
interface ChromeServiceProvider {
    val transportMode: CdpTransportMode
    fun create(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService
}
```

Built-in providers:

- `HttpDiscoveryProvider` → `ChromeImpl` (mode `HTTP`).
- `BrowserWebSocketProvider` → `WebSocketChromeImpl(mode = BROWSER_WS)`.
- `FlattenedSessionProvider` → `WebSocketChromeImpl(mode = BROWSER_WS_FLATTEN)`.

`CdpEndpoint` is a small value object: `host`, `port`, `browserWebSocketUrl`, `externalKey`,
and the requested `CdpTransportMode`. Resolution order:

1. an explicit `browser.cdp.transport` value,
2. the engine provider's `defaultCdpTransport` (issue #19),
3. `HTTP`.

A product plugin may register its own `ChromeServiceProvider` for an engine quirk without
touching the base factory.

## 5. Modules and Key Changes

| Module | File | Change |
|---|---|---|
| `pulsar-common` | `config/CapabilityTypes.java` | Add `browser.cdp.transport` and `browser.cdp.endpoint`. |
| `pulsar-browser` | `api/model/ImplTypes.kt` (or a new `CdpTypes.kt`) | Add `CdpTransportMode` and `CdpEndpoint`. |
| `pulsar-browser` | `api/model/BrowserSettings.kt` | Read `cdpTransport` / `cdpEndpoint`; no engine-name checks. |
| `pulsar-browser` | `chrome/ChromeServices.kt` | Add public `createTransport` and the session-aware `createDevToolsService` overload; document the transport contract as stable. |
| `pulsar-browser` | `chrome/protocol/transport/KtorTransport.kt` | Make it public or expose `KtorTransportFactory`; keep the direct class internal if the factory is public. |
| `pulsar-browser` | `chrome/protocol/transport/ChromeDevToolsImpl.kt` | Accept an optional session id / session channel; use `dispatcher.serialize(..., sessionId)` for page commands; no other behavioral change. |
| `pulsar-browser` | `chrome/protocol/transport/EventDispatcher.kt` | Route responses by global id and events by `sessionId`; add fast failure on `Target.detachedFromTarget`. |
| `pulsar-browser` | `chrome/protocol/transport/WebSocketChromeImpl.kt` | Add `cdpTransportMode`; implement the flatten handshake; keep per-page socket mode for `BROWSER_WS`; stop hardcoding `pageWebSocketUrl` when flattening. |
| `pulsar-browser` | new `chrome/protocol/transport/CdpConnection.kt`, `CdpConnectionMux.kt`, `SessionChannel.kt` | One connection, one id space, session routing. |
| `pulsar-browser` | new `chrome/provider/ChromeServiceProvider.kt` + built-in providers | Capability-based service selection. |
| `pulsar-browser` | `chrome/PulsarBrowser.kt` | Add a constructor/flow that accepts `CdpEndpoint` and settings; keep the existing `browserWebSocketUrl` constructor as a convenience. |
| `pulsar-browser` | `chrome/manage/PulsarBrowserLauncher.kt`, `PulsarBrowserFactory.kt` | Resolve the service through the provider registry and `BrowserEngineProvider`. |
| `pulsar-protocol` | `browser/impl/DefaultBrowserFactory.kt` | Build launchers/providers from the registry instead of a hardcoded `PULSAR_CHROME` map. |
| `pulsar-spring-support` | `PulsarAutoConfiguration.kt` | Allow a `ChromeServiceProvider` or `BrowserEngineProvider` bean to override the default. |
| `pulsar-browser` resources | `META-INF/services/...ChromeServiceProvider` | Register the built-in providers; add the native-image reflection config. |

## 6. Impact on Existing Extension Mechanisms

- **`ChromeService`**: unchanged as the driver contract. The new provider SPI only decides how
  an instance is built. `ExtensionChromeService` (Chrome extension relay) fits the same SPI as
  an additional provider, which validates the abstraction.
- **`Transport`**: unchanged interface; public factory added. Custom transports (tests,
  in-process loopback) become first-class.
- **`ChromeDevToolsImpl`**: stays an implementation detail. Its new session parameter is
  internal; callers use the public factory.
- **`BrowserEngineProvider`** (issue #19): becomes the single place that declares an engine's
  default CDP mode and can create its `ChromeService`. No engine names leak into
  `DefaultBrowserFactory`.
- **`PulsarBrowser`**: the existing `PulsarBrowser(port)` and `PulsarBrowser(browserWebSocketUrl)`
  constructors remain. New code should prefer an endpoint/settings constructor so the provider
  registry is the single selection point.
- **Version skew**: the previously fragile seam was `PulsarBrowser`'s constructor parameter
  type changing from `RemoteChrome` to `ChromeService`. The public SPI introduced here should be
  documented as a compatibility contract and covered by a binary-compatibility test so a future
  refactor cannot silently break plugins compiled against an older BOM.

## 7. Compatibility and Migration

- Default config remains `HTTP`; Chromium discovery, page sockets, and all existing tests are
  unchanged.
- `WebSocketChromeImpl` keeps `BROWSER_WS` behavior as the default for socket-only attach
  flows; `BROWSER_WS_FLATTEN` is opt-in.
- `createDevToolsService(browser, page, config)` keeps its signature. The new
  `createDevToolsService(transport, sessionId, config)` overload is additive.
- `KtorTransport` can stay `internal` if `KtorTransportFactory` is public; choose one and do not
  expose both as mutable API.
- Reconnection:
  - `BROWSER_WS` and `HTTP` keep per-transport reconnect.
  - `BROWSER_WS_FLATTEN` cannot reconnect a session on a new socket because targets are
    connection-scoped. On reconnect, the service must re-run discovery, re-attach targets, and
    rebuild devtools sessions; existing drivers must surface a clear “session lost” error
    instead of hanging.
- The lightpanda plugin can delete its reflection workaround and switch to the public API first,
  then to `BROWSER_WS_FLATTEN` when available.

## 8. Test and Verification Strategy

Unit tests (no real browser):

- Fake `Transport` pair: verify `Target.*` goes to the browser channel and page commands carry
  the expected `sessionId`.
- Mux id allocation: two sessions sending `id=1` receive their own responses; no cross-talk.
- Event routing: session events reach only their session; browser events reach the browser
  channel; unknown session ids are dropped and counted.
- `Target.detachedFromTarget` fails pending session requests quickly.
- `CdpTransportMode` resolution: explicit config → engine default → `HTTP`.
- Binary compatibility: a test that compiles a small plugin-shaped consumer against the public
  factory (or an API-surface check).

Integration tests (tagged `Integration`):

- A local mock CDP WebSocket server that serves only a root socket, implements
  `Target.createTarget`, `Target.attachToTarget`, `Page.navigate`, and `Runtime.evaluate`.
  Verify a full create → attach → navigate → evaluate flow over one socket.
- If `lightpanda` is available in CI, run the same flow end-to-end against
  `lightpanda serve`.
- Chromium regression: `ChromeImpl` HTTP discovery and `WebSocketChromeImpl` per-page sockets
  still pass.

Operational checks:

- Two tabs on one lightpanda connection navigate independently; responses do not cross.
- Closing one tab detaches only that session and leaves the other usable.
- Killing the connection marks all sessions lost without 30 s hangs.

## 9. Task Breakdown

1. **Capability descriptor** — `CdpTransportMode`, `CdpEndpoint`, config keys,
   `BrowserSettings` getters.
2. **Public construction path** — `TransportFactory`, public `createTransport`, session-aware
   `createDevToolsService`; add API-surface/binary-compatibility coverage.
3. **Session multiplexer** — `CdpConnection`, `CdpConnectionMux`, `SessionChannel`, global id
   allocation, response/event routing.
4. **Flattened mode** — `WebSocketChromeImpl` attach handshake, `ChromeDevToolsImpl` session
   routing, `Target.detachedFromTarget` handling.
5. **Provider SPI** — `ChromeServiceProvider`, built-in HTTP/browser-WS/flatten providers,
   `ServiceLoader` registration, Spring contribution.
6. **Factory integration** — resolve providers through `BrowserEngineProvider` and the registry;
   remove engine-name checks.
7. **Reconnection semantics** — re-attach on flattened reconnect, fail-fast on lost sessions.
8. **Tests and docs** — unit, mock-server integration, optional lightpanda IT, operator guide.

## 10. Acceptance Mapping

| Acceptance criterion | How the design satisfies it |
|---|---|
| A plugin can create a CDP devtools session over transports it supplies using public API | Public `TransportFactory`, `createTransport`, and both `createDevToolsService` overloads |
| A non-Chromium engine exposing a single browser-level WS can be driven without `internal`/reflection | `BROWSER_WS_FLATTEN` with attach/session routing and the public factory |
| Existing Chromium behavior is unchanged | `HTTP` remains the default; `ChromeImpl` and per-page sockets are untouched; `BROWSER_WS` keeps its mode |
| Selection is capability-based, not name-based | `browser.cdp.transport` plus `BrowserEngineProvider.defaultCdpTransport`; no engine-name checks |
| One socket supports multiple tabs correctly | `CdpConnectionMux` global id space and per-session event filtering |
