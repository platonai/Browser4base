# Tasks — Engine defect fixes isolated as CDP patches

## T1. Contracts
- [x] `CdpCommandPatch` / `CdpEventPatch` fun interfaces with identity defaults.
- [x] `CdpPatch` aggregate + `CdpPatch.NONE` no-op singleton.
- [x] `CdpPatchProvider` SPI (`engineId`, `createPatch()`).

## T2. Registry and application point
- [x] `CdpPatchRegistry`: `register`, `patchFor`, `registeredEngineIds`, `reload` (synchronized),
      `reset`; engine ids normalized by `EnginePaths` like every other engine id.
- [x] `ServiceLoader` discovery through
      `META-INF/services/ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider`.
- [x] `CdpPatchTransport`: outbound `patchCommand`, inbound `patchEvent`, lifecycle delegated.
- [x] `CdpPatchRegistry.decorate` / `transportFactoryFor` return the argument unchanged when no
      patch is registered, and never stack patches.
- [x] `CdpFrameContract`: router-preserving contract check; verified once per patch at build time
      (throw / empty / invalid JSON / routing fields / idempotency) and per changed frame.

## T3. Wiring
- [x] `BrowserSettings.engineId`.
- [x] `ChromeServiceProvider.create(endpoint, settings, transportFactory)` is the abstract method;
      the two-argument form delegates to it so a plugin never drops the factory.
- [x] `ChromeServiceProviders.create` resolves the engine factory once.
- [x] `PulsarBrowserLauncher.createChromeLauncher` → `ChromeLauncher.chromeService(port)` carries
      the same factory (launch path).
- [x] `ChromeImpl`, `WebSocketChromeImpl`, `CdpWsRpc` create sockets through a `TransportFactory`
      (default `KtorTransportFactory`, i.e. unchanged behavior).
- [x] `createTransport(uri, engineId, factory)` for plugin-supplied sockets.

## T4. Tests
- [x] `CdpPatchTransportTest`: both directions, untouched frames, lifecycle delegation, patch
      failure fallback, routing-breaking and invalid-JSON results discarded.
- [x] `CdpPatchRegistryTest`: registration/override, unknown engine no-op, identity factory,
      `ServiceLoader` discovery, contract self-check (routing fields, invalid JSON, idempotency).
- [x] `EnginePatchWiringTest`: `ChromeServiceProviders.create` passes the patched factory for an
      engine with a patch and the delegate factory otherwise; the convenience overload keeps it.
- [x] `PulsarBrowserLauncherPatchTest`: the launch path carries the patch; Chromium keeps the
      plain factory.
- [x] `./mvnw test -pl pulsar-core/pulsar-browser`.

## T5. Documentation
- [x] `docs/engine-cdp-compat-patch.md`: intent, contract, adding a patch for a new engine, and
      the "core contains no engine branch" constraint.
