# Design: Engine-Aware Context Roots and Profile Identity for Non-Chromium Engines

- Issue: [#19](https://github.com/platonai/Browser4base/issues/19)
- Type: Design proposal (no implementation in this document)
- Modules: `pulsar-common`, `pulsar-browser`, `pulsar-skeleton`, `pulsar-protocol`
- Related: [#20](https://github.com/platonai/Browser4base/issues/20) — both issues share the
  `BrowserEngineProvider` SPI proposed here.

## 1. Problem and Current State

Non-Chromium engines (moli, lightpanda, obscura, …) are driven through the same browser layer
as Chromium, but the directory and identity model still names Chrome:

| Profile kind | Path today | Produced by |
|---|---|---|
| `DEFAULT` | `app-data/browser/chrome/default` | `AppPaths.CONTEXT_DEFAULT_DIR` (static) |
| `SEQUENTIAL` / `TEMPORARY` | `app-data/tmp/<user>/context/groups/<group>/<browserType>/cx.NNN` | `BrowserFiles.computeNextSequentialContextDir` |
| `ATTACHED` | `app-data/tmp/<user>/context/external/cx.ext.<key>` | `ProfilePaths.externalContextDir(key)` |

Concrete observations in 4.12:

- `AppPaths.CONTEXT_DEFAULT_DIR` is a static `browser/chrome/default`
  (`pulsar-core/pulsar-common/src/main/kotlin/ai/platon/pulsar/common/AppPaths.kt`).
- `AppPaths.initialize()` unconditionally creates `browser/chrome/prototype` and
  `browser/chrome/default`, so the presence of `browser/chrome/default` is not evidence that
  Chrome ever ran.
- `BrowserFiles.computeNextSequentialContextDir0` resolves the sequential base with
  `AppPaths.getContextBaseDir(group, fingerprint.browserType)`. `fingerprint.browserType` is the
  `BrowserType` enum, whose only browser value is `PULSAR_CHROME`, so every engine lands in a
  `PULSAR_CHROME` directory.
- `BrowserFiles.cleanUpContextDir` hardcodes the child directory name `PULSAR_CHROME`, so a
  non-Chromium user-data directory is never cleaned.
- `ProfilePaths.defaultContextDir(engine)` already names the engine, but only for the `DEFAULT`
  mode. It compares the engine string against `"chrome"` and returns a Chrome path otherwise.
  The engine is read from the ad-hoc key `browser.channel` inside
  `DefaultBrowserProfileGenerator`, not passed through a base-level abstraction.
- `MultiPrivacyContextManager.killZombieBrowserForcefully` kills zombies using
  `PrivacyContext.DEFAULT_CONTEXT_DIR` instead of `profile.contextDir`.

### Why a product-side rename is not sufficient

`ProfileId` derives identity and lifecycle from the path:

```kotlin
val isDefault get() = contextDir == ProfilePaths.DEFAULT_CONTEXT_DIR
val isPermanent get() = isSystemDefault || isDefault || isPrototype
```

Renaming `browser/chrome/default` to `browser/moli/default` makes `isDefault` false and
`isPermanent` false. The manager then files the context under `temporaryContexts` (idle close,
capacity accounting), skips `killZombieBrowserForcefully`, and other base code treats the
profile as custom. The sequential allocator is base-owned too: file-lock rotation, `maxAgents`
pre-creation, sorting, and cleanup all live in `BrowserFiles`. Reimplementing them in the
product would fork recovery and locking semantics.

## 2. Goals and Non-Goals

Goals:

1. Every context root is engine-named: `DEFAULT`, `SEQUENTIAL`/`TEMPORARY`, `PROTOTYPE`, and
   `EXTERNAL`.
2. Profile permanence and lifecycle no longer depend on equality with a single Chrome constant.
3. Engine identity is resolved through an SPI, not through engine names in generic factory or
   path logic.
4. Existing Chromium paths and behavior are byte-for-byte unchanged.
5. Cleanup and zombie handling work for engine-named directories.

Non-goals:

- Automatically migrating browser data between engines. Cookies and local storage are
  engine-specific; a cross-engine move is never implicitly safe.
- Replacing the `BrowserType` enum. It describes a behavioral family (native vs. CDP-driven),
  not a product engine.
- Running several engines inside one configured profile pool.

## 3. Options and Trade-offs

### Option A — Add one `BrowserType` enum value per engine

Add `MOLI`, `LIGHTPANDA`, `OBSCURA` to `BrowserType`. Rejected:

- Every new engine requires a base release and an enum change.
- All `when (browserType)` sites (including downstream products) become non-exhaustive.
- `BrowserType` conflates behavioral family with product identity.

### Option B — Free-form engine id passed to path functions

Introduce an `engine: String` parameter and a config key such as `browser.engine`. Accepted as
the low-level mechanism, but insufficient alone: callers still need to know whether an engine
supports launcher creation, which CDP transport it speaks, and which directory segments are
legacy-compatible.

### Option C — SPI engine descriptor plus free-form engine id (recommended)

Option B plus a `BrowserEngineProvider` SPI and a registry. This is the only option that keeps
engine knowledge in the engine's own module and lets the base stay engine-agnostic. It also
gives issue #20 a natural home for the CDP transport capability descriptor.

### Option D — Classify identity by path shape only

Change `ProfileId.isDefault` to “the directory is named `default` under a `browser/` root”.
Necessary as a safety net, but not sufficient: operators still cannot see which engine owns a
`cx.NNN` directory, and generators still produce Chrome-named paths.

## 4. Recommended Architecture

### 4.1 Core concepts

- **Engine id**: a lower-case, path-safe identifier chosen by the engine provider
  (`chrome`, `moli`, `lightpanda`, …). It is configuration data, not an enum.
- **Profile segment**: the directory segment the engine owns. For Chromium it is
  `chrome` (default/prototype) and `PULSAR_CHROME` (sequential, legacy). For a new engine it is
  the engine id.
- **Profile kind**: the role of a context (`SYSTEM_DEFAULT`, `DEFAULT`, `PROTOTYPE`,
  `SEQUENTIAL`, `TEMPORARY`, `EXTERNAL`, `CUSTOM`). Kind, not path equality, drives lifecycle.
- **Engine registry**: resolves an engine id to a provider; the default provider is Chromium.

### 4.2 SPI

```kotlin
// pulsar-common: dependency-free value object, so path functions never depend on pulsar-browser
data class EnginePaths(
    val engineId: String,
    val profileDirName: String,
    val sequentialDirName: String,
)

interface BrowserEngineProvider {
    /** Stable, lower-case, path-safe engine id, e.g. "chrome", "moli", "lightpanda". */
    val engineId: String

    /** Behavioral family used by the existing driver code. */
    val browserType: BrowserType

    /** Directory segment for browser data roots (default/prototype). Chromium: "chrome". */
    val profileDirName: String

    /** Legacy directory segment for sequential/group contexts. Chromium: "PULSAR_CHROME". */
    val sequentialDirName: String

    /** The dependency-free view consumed by AppPaths / BrowserFiles / ProfilePaths. */
    val enginePaths: EnginePaths
        get() = EnginePaths(engineId, profileDirName, sequentialDirName)

    /** Default CDP transport capability; see issue #20. */
    val defaultCdpTransport: CdpTransportMode

    /** Create the launcher for this engine, or null if the engine is attach-only. */
    fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher?

    /** Create a browser service for an endpoint, or null if HTTP discovery is unsupported. */
    fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService?
}
```

The registry is loaded like the existing fingerprint SPI
(`FingerprintGeneratorLoader`): `ServiceLoader` from the classpath, optionally from a plugin
directory, with programmatic registration and a Spring bean contribution path. If no provider
matches `browser.engine`, startup fails with a clear error instead of silently falling back to
Chrome.

### 4.3 Path model

Add engine-aware functions while keeping the old ones as Chrome aliases:

```kotlin
// pulsar-common
AppPaths.contextBaseDir(engine: EnginePaths): Path
AppPaths.browserDataDir(engine: EnginePaths): Path

// pulsar-browser
ProfilePaths.defaultContextDir(engine: EnginePaths): Path
ProfilePaths.prototypeContextDir(engine: EnginePaths): Path
ProfilePaths.externalContextDir(engine: EnginePaths?, key: String): Path
```

Resulting layout:

| Kind | Chromium (unchanged) | Non-Chromium engine `moli` |
|---|---|---|
| `DEFAULT` | `browser/chrome/default` | `browser/moli/default` |
| `PROTOTYPE` | `browser/chrome/prototype` | `browser/moli/prototype` |
| `SEQUENTIAL` | `context/groups/<g>/PULSAR_CHROME/cx.NNN` | `context/groups/<g>/moli/cx.NNN` |
| `TEMPORARY` | `context/tmp/groups/<g>/<dd>/cx.<rand>` | same, optionally `.../<dd>/moli/...` |
| `EXTERNAL` | `context/external/cx.ext.<key>` | `context/external/moli/cx.ext.<key>` |

Notes:

- `DEFAULT`/`PROTOTYPE` use the lower-case `profileDirName`; `SEQUENTIAL` uses
  `sequentialDirName`, which is `PULSAR_CHROME` for Chromium for backward compatibility.
- `TEMPORARY` is left structurally unchanged in phase 1. Adding an engine segment there changes
  existing random paths; it is opt-in and covered by migration.
- For `EXTERNAL`, the **key stays engine-agnostic** so reconnects keep the same identity. The
  engine is an optional parent directory for new attachments; the flat
  `context/external/cx.ext.<key>` form remains readable and is still classified as external by
  prefix.

### 4.4 Identity model

Replace path-equality lifecycle flags with an explicit kind:

```kotlin
enum class ProfileKind { SYSTEM_DEFAULT, DEFAULT, PROTOTYPE, SEQUENTIAL, TEMPORARY, EXTERNAL, CUSTOM }

data class ProfileId(
    val contextDir: Path,
    val browserType: BrowserType,
    val engineId: String = ChromiumEngineProvider.ENGINE_ID,
    val kind: ProfileKind = ProfileKind.infer(contextDir, enginePaths),
) : Comparable<ProfileId> {
    val isDefault get() = kind == ProfileKind.DEFAULT
    val isPrototype get() = kind == ProfileKind.PROTOTYPE
    val isPermanent get() = kind in setOf(ProfileKind.SYSTEM_DEFAULT, ProfileKind.DEFAULT, ProfileKind.PROTOTYPE)
    val isTemporary get() = kind == ProfileKind.TEMPORARY
    val isExternal get() = kind == ProfileKind.EXTERNAL
}
```

`kind` is inferred from the registered engine roots (`browser/<segment>/default`,
`browser/<segment>/prototype`) and from the documented `context/groups` / `context/tmp` /
`context/external` prefixes. Equality, hash code, and `compareTo` stay based on `contextDir`
and `browserType` so existing maps and tests do not change. `engineId` is metadata used for
display and directory computation; it must not cause two profiles to compare equal when their
paths differ.

### 4.5 Generator flow

- `BrowserProfileGenerator` gets an `engine: BrowserEngineProvider` property with a Chromium
  default.
- `BrowserProfileGeneratorFactory` resolves the engine from `browser.engine` through the
  registry and injects it into the generator instance.
- `DefaultBrowserProfileGenerator` always calls
  `ProfilePaths.defaultContextDir(engine)`; the `"chrome"` string comparison is removed.
- `SequentialBrowserProfileGenerator` calls
  `BrowserFiles.computeNextSequentialContextDir(group, engine, fingerprint, maxAgents)`.
- `RandomBrowserProfileGenerator` calls
  `BrowserFiles.computeRandomTmpContextDir(group, engine, fingerprint)`.
- Attached contexts call `ProfilePaths.externalContextDir(engine, key)`.

## 5. Modules and Key Changes

| Module | File | Change |
|---|---|---|
| `pulsar-common` | `AppPaths.kt` | Add engine-aware `browserDataDir`, `contextBaseDir`, `getTmpContextBaseDir`; stop eagerly creating Chrome roots for non-Chromium engines. Keep `CONTEXT_DEFAULT_DIR` as a Chromium alias. |
| `pulsar-common` | `BrowserFiles.kt` | Add `engine` parameters to sequential/random allocation; replace hardcoded `PULSAR_CHROME` in `cleanUpContextDir`; extend cleanup depth if an engine segment is added. |
| `pulsar-common` | `CapabilityTypes.java` | Add the generic `browser.engine` key. Deprecate product-specific `browser.channel` usage in base. |
| `pulsar-common` | new `browser/EnginePaths.kt` | Dependency-free value object passed to path/allocation functions, so `pulsar-common` never depends on `pulsar-browser`. |
| `pulsar-browser` | `api/model/ProfilePaths.kt` | Add engine-aware default/prototype/external functions; keep old signatures as Chrome aliases. |
| `pulsar-browser` | `api/ProfileId.kt` | Add `engineId` and `ProfileKind`; make `isDefault`/`isPermanent` kind-based. |
| `pulsar-browser` | `api/BrowserProfile.kt` | Thread the engine through `createDefault`, `createPrototype`, `createNextSequential`, `createRandomTemp`; pass kind to `ProfileId`. |
| `pulsar-browser` | `api/BrowserId.kt` | `external(key, browserType, engineId)`; keep the flat external path for existing keys. |
| `pulsar-browser` | `api/manage/AbstractBrowserFactory.kt`, `PulsarBrowserFactory.kt`, `PulsarBrowserLauncher.kt` | Resolve the engine/launcher through the registry; stop hardcoding `BrowserType.PULSAR_CHROME`. |
| `pulsar-browser` | new `api/engine/BrowserEngineProvider.kt`, `BrowserEngineRegistry.kt` | SPI and registry described above. |
| `pulsar-skeleton` | `browser/privacy/BrowserProfileGenerator.kt` | Use the injected engine instead of reading `browser.channel`; remove the `"chrome"` comparison. |
| `pulsar-skeleton` | `browser/privacy/BrowserProfileGeneratorFactory.kt` | Inject the resolved engine into every generator. |
| `pulsar-protocol` | `emulator/context/MultiPrivacyContextManager.kt` | `killZombieBrowserForcefully` uses `profile.contextDir`; cleanup uses the profile's engine segment. |
| `pulsar-protocol` | `browser/impl/DefaultBrowserFactory.kt` | Build the launcher map from registered providers instead of a hardcoded `PULSAR_CHROME` entry. |

## 6. Impact on Existing Extension Mechanisms

- **Profile generators**: the class-name config (`privacy.agent.generator.class`) and the mode
  → class map in `BrowserProfileGeneratorFactory` stay unchanged. Only the engine injection is
  new.
- **Browser factory / launcher**: `BrowserFactory` and `BrowserLauncher` signatures stay
  unchanged. `PulsarBrowserFactory` becomes the built-in Chromium provider implementation;
  product plugins register their own `BrowserEngineProvider` instead of patching the factory.
- **Spring wiring**: `PulsarAutoConfiguration.browserFactory` keeps its
  `@ConditionalOnMissingBean` default. A product can contribute a `BrowserEngineProvider` bean
  or override the factory bean. No Spring requirement is introduced; the plain
  `TrivialContextDefaults` path works through the registry.
- **New `ServiceLoader` resource**: `META-INF/services/...BrowserEngineProvider` registers the
  Chromium provider in `pulsar-browser`. Native-image builds need the corresponding reflection
  entry, following the existing fingerprint-loader precedent.
- **No engine names in generic code**: the only place that knows `"chrome"` or `"moli"` is the
  engine provider module. The registry, factories, generators, paths, and cleanup code receive
  an engine descriptor or an engine id.

## 7. Compatibility and Migration

### Compatibility guarantees

- Chromium keeps `browser/chrome/default`, `browser/chrome/prototype`, and
  `context/groups/<g>/PULSAR_CHROME/cx.NNN`.
- `AppPaths.CONTEXT_DEFAULT_DIR`, `ProfilePaths.DEFAULT_CONTEXT_DIR`, and
  `PrivacyContext.DEFAULT_CONTEXT_DIR` remain as deprecated aliases that resolve to the
  Chromium default.
- Existing `ProfileId` construction keeps working; new parameters have defaults.
- Existing external keys keep their flat `context/external/cx.ext.<key>` directories and remain
  classified as external.

### Migration rules

1. **Never rename automatically.** A directory may contain live browser data and locked
   contexts.
2. **Chrome is a no-op.** The Chromium provider's segments reproduce the historical layout, so
   no migration is needed.
3. **Same-engine rename is opt-in.** Provide a maintenance command (CLI or startup flag) that,
   under the context lock, moves a legacy `browser/chrome/*` directory to
   `browser/<engine>/*` only when the configured engine matches the data. Cross-engine moves
   are refused.
4. **External directories** are virtual for attached browsers and must never be moved. New
   attachments may use the engine-qualified parent; old ones stay flat.
5. **Cleanup** must recognize both the old and new layouts during a transition window, using the
   registered engine segments rather than a hardcoded string.

## 8. Test and Verification Strategy

Unit tests:

- `ProfilePaths.defaultContextDir` for Chromium, `moli`, an unknown engine, and an illegal
  engine segment.
- Sequential/random path computation for Chromium (exact legacy path) and for a non-Chromium
  engine.
- `ProfileId.isDefault`/`isPermanent`/`isTemporary`/`isExternal` for every `ProfileKind`,
  including `browser/moli/default`.
- `BrowserFiles.cleanUpContextDir` with a non-Chromium user-data directory; verify the
  hardcoded-name bug is gone.
- `BrowserEngineRegistry` resolution, duplicate ids, missing id, and fallback behavior.
- `MultiPrivacyContextManager` zombie kill target equals `profile.contextDir`.

Integration tests (tagged `Integration`):

- A fake non-Chromium `BrowserEngineProvider` registered in a test classpath produces
  engine-named directories and permanent lifecycle behavior.
- Chromium regression: default, sequential, and external paths are unchanged.

Manual/operational verification:

- Start an app with `browser.engine=moli`, run a default session and a swarm pool, and confirm
  `browser/moli/default` and `context/groups/<g>/moli/cx.NNN`.
- Inspect cleanup logs and confirm stale non-Chromium contexts are removed.

## 9. Task Breakdown

1. **SPI and registry** — add `BrowserEngineProvider`, `BrowserEngineRegistry`, the Chromium
   provider, `ServiceLoader` registration, and the `browser.engine` config key.
2. **Path primitives** — engine-aware functions in `AppPaths`, `ProfilePaths`, `BrowserFiles`;
   keep legacy aliases.
3. **Identity** — `ProfileKind` and engine-aware `ProfileId`/`BrowserProfile`; update lifecycle
   flags.
4. **Generators and factories** — inject the engine into profile generators and resolve
   launchers through the registry.
5. **Attached contexts** — engine-qualified parent for new keys, flat fallback for old keys.
6. **Cleanup and zombie handling** — remove hardcoded `PULSAR_CHROME`, use `profile.contextDir`.
7. **Migration command** — opt-in, lock-protected, same-engine-only rename.
8. **Tests and docs** — unit, integration, regression, and operator documentation.

## 10. Acceptance Mapping

| Acceptance criterion | How the design satisfies it |
|---|---|
| A moli session and swarm pool report/store engine-named dirs | Engine-aware default and sequential allocation through `BrowserEngineProvider` |
| `ProfileId.isDefault`/`isPermanent` semantics unchanged for default-style profiles | `ProfileKind` replaces path equality with Chrome |
| Chrome behavior and paths unchanged | Chromium provider reproduces `chrome` / `PULSAR_CHROME` segments |
| Cleanup and zombie handling work | Cleanup reads the engine segment; zombie killer uses `profile.contextDir` |
| No hardcoded engine names in factory logic | Registry + SPI; engine names live only in provider modules |
