# Tasks — Issue #20

## T1. Capability descriptor
- [x] `CapabilityTypes` — `browser.cdp.transport`, `browser.cdp.endpoint`.
- [x] `api/model/CdpTypes.kt` — `CdpTransportMode`, `CdpEndpoint`.
- [x] `BrowserSettings` — `cdpTransport` / `cdpEndpoint` with
      explicit → engine default → `HTTP` resolution.

## T2. Public construction path
- [x] `TransportFactory` + `KtorTransportFactory`.
- [x] `createTransport(uri, factory)`.
- [x] `createDevToolsService(transport, targetSessionId, config)` overload.
- [x] `CdpSessionFactory` + `createCdpSessionFactory(...)` for several tabs over one socket.

## T3. Multiplexer
- [x] `CdpConnection` — one physical transport, one inbound loop.
- [x] `CdpConnectionMux` — global ids, session channels, response/event routing.
- [x] `SessionChannel` — `Transport` view with `sessionId` injection and scoped dispatch.
- [x] `Target.detachedFromTarget` fast-fail.

## T4. Flattened mode
- [x] `WebSocketChromeImpl` — `cdpTransportMode`, flatten attach handshake.
- [x] `ChromeDevToolsImpl` — build over session channel (no behavioral change for HTTP).

## T5. Provider SPI
- [x] `ChromeServiceProvider` + built-in providers + registry.
- [x] `PulsarBrowser` endpoint/settings constructor.

## T6. Tests
- [x] Fake `Transport` pair: `Target.*` → browser channel, page commands carry `sessionId`.
- [x] Mux id allocation: two sessions with `id=1` do not cross-talk.
- [x] Event routing: session-only events, browser events once, unknown session dropped.
- [x] `Target.detachedFromTarget` fails pending requests quickly.
- [x] Reconnect fails pending requests with "session lost" and drops the old page sessions.
- [x] `createTransport` delegate + provider registry resolution per transport mode.
- [x] `BrowserSettings.cdpTransport` / `cdpEndpoint` resolution order.
- [x] `CdpTransportMode` resolution.
- [x] Run `./mvnw test -pl pulsar-core/pulsar-browser`.

