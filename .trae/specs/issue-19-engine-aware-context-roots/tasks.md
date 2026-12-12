# Tasks — Issue #19

## T1. pulsar-common path primitives
- [x] `common/browser/EnginePaths.kt` — dependency-free value object.
- [x] `AppPaths` — `browserDataDir(engine)`, `contextBaseDir(group, engine)`,
      `getTmpContextBaseDir(group, engine)`; legacy overloads unchanged.
- [x] `BrowserFiles` — engine-aware sequential/random allocation; engine-segment registry;
      `cleanUpContextDir` no longer hardcodes `PULSAR_CHROME`.
- [x] `CapabilityTypes` — add `BROWSER_ENGINE = "browser.engine"`.

## T2. pulsar-browser engine SPI
- [x] `api/engine/BrowserEngineProvider.kt` — interface + `EnginePaths` re-export.
- [x] `api/engine/ChromiumEngineProvider.kt` — Chromium implementation.
- [x] `api/engine/BrowserEngineRegistry.kt` — ServiceLoader + programmatic registry,
      resolution rules, segment registration.
- [x] `src/main/resources/META-INF/services/...BrowserEngineProvider`.

## T3. Paths and identity
- [x] `ProfilePaths` — engine-aware default/prototype/external + legacy aliases.
- [x] `ProfileId` / `ProfileKind` — kind-based lifecycle; equality unchanged.
- [x] `BrowserProfile` — engine-aware factories.

## T4. Generators and factories
- [x] `BrowserProfileGenerator` — engine property (Chromium default).
- [x] `Default`/`Sequential`/`Random` generators — engine-aware paths; drop `browser.channel`.
- [x] `BrowserProfileGeneratorFactory` — resolve + inject engine.
- [x] `DefaultBrowserFactory` — launchers from the registry.

## T5. Cleanup and zombie handling
- [x] `MultiPrivacyContextManager.killZombieBrowserForcefully` → `profile.contextDir`.

## T6. Tests
- [x] `ProfilePaths` engine paths (chromium / moli / illegal).
- [x] `ProfileKind` / `ProfileId` flags for every kind.
- [x] `BrowserFiles.cleanUpContextDir` engine-named user data dir.
- [x] `BrowserEngineRegistry` resolution, duplicates, unknown id.
- [x] Run `./mvnw test -pl pulsar-core/pulsar-common` and
      `./mvnw test -pl pulsar-core/pulsar-browser`.

