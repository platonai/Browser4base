# Spec — Issue #19: Engine-aware context roots and profile identity

- Issue: https://github.com/platonai/Browser4base/issues/19
- Design: `docs/design/issue-19-engine-aware-context-roots-and-profile-identity.md`
- Modules: `pulsar-common`, `pulsar-browser`, `pulsar-skeleton`, `pulsar-protocol`

## 1. Problem

Every browser context root is named `chrome`/`PULSAR_CHROME`, profile permanence is decided by
path equality with a single Chrome constant, and generator/factory code reads the ad-hoc
`browser.channel` key. A non-Chromium engine (moli, lightpanda, …) therefore lands in a
Chrome-named directory, is classified as a temporary/custom profile, and is never cleaned up.

## 2. Goal

1. Every context root is engine-named: `DEFAULT`, `PROTOTYPE`, `SEQUENTIAL`, `TEMPORARY`,
   `EXTERNAL`.
2. Profile permanence/lifecycle is driven by an explicit `ProfileKind`, not path equality.
3. Engine identity is resolved through a `BrowserEngineProvider` SPI + registry; no engine
   names are hardcoded in factories, generators, path logic or cleanup.
4. Existing Chromium paths and behavior are byte-for-byte unchanged (`browser/chrome/...`,
   `context/groups/<g>/PULSAR_CHROME/cx.NNN`).
5. Cleanup and zombie handling work for engine-named directories.

## 3. Requirements

### 3.1 Dependency-free path model (`pulsar-common`)

- Add `EnginePaths(engineId, profileDirName, sequentialDirName)`; `pulsar-common` must not
  depend on `pulsar-browser`.
- `AppPaths`:
  - `browserDataDir(engine)` → `DATA_DIR/browser/<profileDirName>`
  - `contextBaseDir(group, engine)` → `context/groups/<group>/<sequentialDirName>`
  - `getTmpContextBaseDir(group, engine)`
  - keep the old `getContextBaseDir(group, browserType)` as a Chromium alias.
- `BrowserFiles`:
  - `computeNextSequentialContextDir(group, engine, fingerprint, maxAgents)`
  - `computeRandomTmpContextDir(group, engine)`
  - keep old overloads delegating to the Chromium legacy segments;
  - `cleanUpContextDir` must not hardcode `PULSAR_CHROME`: it deletes child dirs named after
    any registered engine segment (case-insensitive), seeded with the legacy Chromium names.
  - expose `registerEngineDirectoryNames(names)` so providers can register their segments.
- `CapabilityTypes`: add generic `browser.engine`.

### 3.2 Engine SPI (`pulsar-browser`)

- `BrowserEngineProvider`:
  - `engineId`, `browserType`, `profileDirName`, `sequentialDirName`, `enginePaths`,
    `createLauncher(conf, settings)`, `createBrowserService(...)`.
- `ChromiumEngineProvider`: `chrome` / `PULSAR_CHROME` / `BrowserType.PULSAR_CHROME`;
  creates `PulsarBrowserLauncher`.
- `BrowserEngineRegistry`:
  - `ServiceLoader` discovery + programmatic `register`, deduplicated by `engineId`;
  - `resolve(engineId)` — blank/`chrome` → Chromium; unknown non-blank → clear failure
    (never silently fall back to Chrome);
  - registers each provider's directory segments for cleanup.
- `META-INF/services/...BrowserEngineProvider` registers the Chromium provider.

### 3.3 Paths and identity (`pulsar-browser`)

- `ProfilePaths`:
  - `defaultContextDir(engine: EnginePaths)`, `prototypeContextDir(engine)`,
    `externalContextDir(engine: EnginePaths?, key)`;
  - old signatures stay as Chromium aliases.
- `ProfileKind { SYSTEM_DEFAULT, DEFAULT, PROTOTYPE, SEQUENTIAL, TEMPORARY, EXTERNAL, CUSTOM }`
  inferred from the documented path shapes (browser root, `context/groups`, `context/tmp`,
  `context/external`).
- `ProfileId` gains `engineId` (metadata only, default `chrome`) and `kind`; equality,
  hash code and ordering stay based on `contextDir` + `browserType`.

### 3.4 Wiring

- `BrowserProfileGenerator` holds an engine (Chromium default).
- `DefaultBrowserProfileGenerator` calls `ProfilePaths.defaultContextDir(engine)`; the
  `"chrome"` string comparison and `browser.channel` read disappear.
- `Sequential` / `Random` generators pass the engine into `BrowserFiles`.
- `BrowserProfileGeneratorFactory` resolves the engine from `browser.engine` and injects it.
- `BrowserProfile.createDefault/createPrototype/createNextSequential/createRandomTemp` accept
  an engine.
- `DefaultBrowserFactory` builds launchers from registered providers instead of a hardcoded
  `PULSAR_CHROME` map.
- `MultiPrivacyContextManager.killZombieBrowserForcefully` targets `profile.contextDir`.

## 4. Acceptance criteria

- A `browser.engine=moli` default session produces `browser/moli/default` and is permanent.
- Sequential contexts for a non-Chromium engine land in `context/groups/<g>/moli/cx.NNN`.
- `ProfileId.isDefault`/`isPermanent`/`isTemporary`/`isExternal` are kind-based and unchanged
  for Chromium.
- Chromium paths do not change.
- Cleanup removes non-Chromium user-data dirs; zombie kill uses `profile.contextDir`.
- No engine name is hardcoded in factory/generator/path/cleanup logic.

## 5. Out of scope

- Automatic cross-engine data migration.
- Replacing the `BrowserType` enum.
- Multiple engines inside one configured profile pool.
