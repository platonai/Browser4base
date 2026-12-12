# Spec — Issue #20: Single-socket CDP transport

- Issue: https://github.com/platonai/Browser4base/issues/20
- Design: `docs/design/issue-20-single-socket-cdp-transport.md`
- Builds on: issue #19 (`BrowserEngineProvider` / `BrowserEngineRegistry`)

## 1. Problem

`pulsar-browser` only drives CDP servers that speak Chromium's HTTP discovery
(`/json/list`, `/json/new`) and open a per-page socket. An engine that exposes a single
browser-level WebSocket (lightpanda `serve`, Chrome built-in remote debugging) cannot be
driven: `createDevTools0` hardcodes `ws://host:port/devtools/page/<id>` (404), and
`ChromeDevToolsImpl` has no `Target.attachToTarget` / `sessionId` routing. Plugin authors can
only work around it through reflection over `internal` classes.

## 2. Goal

1. A plugin can build a devtools session over caller-supplied transports using public API only.
2. A single browser-level WebSocket can host several tab sessions with `Target.attachToTarget`
   + `sessionId`, without cross-talk or request-id collisions.
3. Existing Chromium behavior (HTTP discovery + per-page sockets) is unchanged.
4. Selection is capability-based (`browser.cdp.transport`), never engine-name based.
5. Lost sessions fail fast instead of waiting for the 30 s read timeout.

## 3. Requirements

### 3.1 Capability descriptor

- `CdpTransportMode { HTTP, BROWSER_WS, BROWSER_WS_FLATTEN }` with lenient `fromString`.
- `CdpEndpoint(host, port, browserWebSocketUrl, externalKey, transportMode)`.
- `CapabilityTypes`: `browser.cdp.transport`, `browser.cdp.endpoint`.
- `BrowserSettings.cdpTransport` / `cdpEndpoint`; resolution order: explicit config →
  engine provider `defaultCdpTransport` → `HTTP`.

### 3.2 Public construction path

- `TransportFactory` + `KtorTransportFactory`; `KtorTransport` stays internal.
- `createTransport(uri, factory)`.
- `createDevToolsService(transport, targetSessionId, config)` overload; existing overloads
  keep their signatures. The session id is fixed, so this overload hosts exactly one tab.
- `CdpSessionFactory` + `createCdpSessionFactory(transport, config, ownsTransport)` for
  several tabs over one socket: `attach(targetId)` runs `Target.attachToTarget(flatten = true)`
  and returns one client per tab, `detach(targetId)` ends a session, `close()` tears the
  factory down.
- A `Transport` has one message-handler slot; the mux owns it exclusively. Additional
  consumers must go through the factory, never by adding a second handler to the transport.

### 3.3 Single-socket multiplexer

- `CdpConnection`: one physical transport, one inbound loop.
- `CdpConnectionMux`:
  - global request-id allocator (global id → owning session channel, original id);
  - `sessionId` → session channel;
  - responses routed by owner; unknown owner dropped and counted;
  - events with `sessionId` routed to that session only;
  - browser events (no `sessionId`) delivered once to browser-level consumers;
  - `Target.detachedFromTarget` closes the session channel and fast-fails its pending requests.
- `SessionChannel : Transport`: `send` injects `sessionId` and rewrites ids; `addMessageHandler`
  receives only its own frames; `close` detaches without killing the shared connection.

### 3.4 Flattened mode

- `WebSocketChromeImpl(cdpTransportMode)`:
  - `BROWSER_WS` keeps per-page sockets (default for socket-only attach flows);
  - `BROWSER_WS_FLATTEN` keeps one connection for discovery, attach and devtools;
  - `Target.attachToTarget { targetId, flatten = true }` returns the `sessionId`;
  - `createDevTools` builds `ChromeDevToolsImpl(browserChannel, sessionChannel, config)`.
- `ChromeDevToolsImpl` stays internal; `Target.*` commands keep going to the browser channel,
  page commands go to the session channel (which carries `sessionId`).

### 3.5 Provider SPI

- `ChromeServiceProvider { transportMode; create(endpoint, settings) }`.
- Built-ins: `HttpDiscoveryProvider` (`ChromeImpl`), `BrowserWebSocketProvider`
  (`WebSocketChromeImpl(BROWSER_WS)`), `FlattenedSessionProvider`
  (`WebSocketChromeImpl(BROWSER_WS_FLATTEN)`).
- `ChromeServiceProviders` registry with built-ins + programmatic registration; resolution by
  `CdpTransportMode`.
- `PulsarBrowser` accepts a `CdpEndpoint`/settings constructor; existing constructors remain.

## 4. Acceptance criteria

- Public API (`TransportFactory`, `createTransport`, session-aware `createDevToolsService`)
  lets a plugin build a devtools session without `internal`/reflection.
- A single browser WebSocket drives several tabs via flatten + `sessionId`.
- Chromium `HTTP` discovery and per-page sockets are unchanged and remain the default.
- Two sessions sending `id=1` receive their own responses.
- Session events never reach another tab; browser events are not broadcast per tab.
- `Target.detachedFromTarget` fails pending session requests quickly.

## 5. Out of scope

- Replacing CDP protocol types or `ChromeService`/`Transport` contracts.
- HTTP discovery emulation for engines that do not serve it.
- Transparent re-attach of a lost flattened session (fail fast instead).
