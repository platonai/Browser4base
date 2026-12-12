# Spec — CDP call-level metrics (issue #16)

## 1. Problem

Every upper layer (`browser4-cli` / `browser4-rest` / `browser4-agentic`) ends up in CDP
calls, but the base library cannot answer:

1. how long did one tool action spend in CDP?
2. how many CDP round trips did it take, and how many were retried?
3. is the slowness network, page blocking, or queueing?

Only the coarse "tool total duration" exists, so the upper layer cannot break it down. The
upper layer already runs two metric stacks: Micrometer in Browser4 and Codahale/Dropwizard in
`pulsar-browser`. This change adds **base-library call-level instrumentation** so the upper
layer can obtain "CDP round trips and time for one tool action" by taking differences.

## 2. Current facts

`DirectChromeProtocol` is the single funnel: all suspend CDP calls are exactly six calls on
`remoteDevTools` (`ChromeDevToolsService`):

| Site | Call |
|---|---|
| `command()` (no result) | `remoteDevTools.execute(method, params, EmptyResult::class)` |
| `command<T>()` | `remoteDevTools.execute(method, params, T::class, returnProperty)` |
| `listCommand()` | `remoteDevTools.invoke(...)` |
| `nestedListCommand()` | `remoteDevTools.invoke(...)` |
| `onEvent()` | `remoteDevTools.addEventListener(...)` |
| `executeCdpCommand()` | `remoteDevTools.invoke(method, params, Any::class)` |

Existing reusable metrics: `c.i.WebSocketClient.requests` (transport), `c.i.BasicDevTools.*`
(ChromeDevToolsImpl, `SharedMetricRegistries`), `CdpEventMetrics` (registry-independent drop
counter). The transport's `SharedMetricRegistries` registry is **not** the registry the product
reads (`MetricsSystem.reg`), so new call metrics must land in `MetricsSystem.defaultMetricRegistry`.

## 3. Goal

Add call-level CDP metrics, tagged by method, registered in
`MetricsSystem.defaultMetricRegistry` (Codahale), consumable by difference on the upper layer.

| Metric | Type | Dimension | Purpose |
|---|---|---|---|
| `cdp.call.duration.<method>` | Timer | `method` | one instrumented call (includes local dispatch and response decoding); P50/P99 from the snapshot |
| `cdp.call.total.<method>` | Meter | `method` | call count (same count as duration) |
| `cdp.call.errors.<method>.<code>` | Meter | `method`, `code` | failures and failure type |
| `cdp.call.retries.<method>` | Meter | `method` | retries performed by `RobustRPC` (lower bound) |
| `cdp.inflight` | Gauge | — | concurrent in-flight CDP calls |
| `cdp.event.subscribe.duration.<name>` | Timer | `name` | `addEventListener` registration time |
| `cdp.event.subscribe.total.<name>` | Meter | `name` | event subscriptions |
| `cdp.event.subscribe.errors.<name>.<code>` | Meter | `name`, `code` | failed subscriptions |
| `cdp.event.dropped.<event>` | Meter | `event` | events dropped because they could not be decoded |

Codahale has no tag support: the dimension is the flattened name suffix, so a metric is looked
up by name (`cdp.call.total.Page.navigate`). All names are therefore `shared=true` — process
wide, not per session; concurrent sessions pollute one another and the upper layer must take
differences.

## 4. Requirements

### 4.1 `CdpMetrics` (new, `pulsar-browser`)

`ai.platon.pulsar.chrome.metrics.CdpMetrics` is the only instrumentation surface:

- `install(registry: MetricRegistry)` / `uninstall(registry)` / `uninstall()` / `isEnabled` —
  install registers the `cdp.inflight` gauge, creates per-method metrics lazily and is reference
  counted (several `MetricsSystem` instances can share the static registry); the last release
  makes every recording call a no-op again.
- `inline suspend fun <T> measure(method: String, block: suspend () -> T): T` — when disabled it
  calls `block()` directly through an inlined body: **no object allocation, no extra
  suspension point**. When enabled it:
  - increments inflight before the call and decrements it in `finally` (exceptions and
    cancellation cannot leak it);
  - always updates `cdp.call.duration` and `cdp.call.total` exactly once per call (paired),
    including failures and cancellation;
  - on a non-cancellation `Throwable` (a timeout counts as a failure) marks
    `cdp.call.errors.<method>.<code>` and stamps `ChromeDriverException.cdpMethod = method` so a
    retrying layer can attribute the retry;
  - rethrows the original throwable unchanged (type and message).
- `inline fun <T> measureEventListener(method: String, block: () -> T): T` — the synchronous
  variant for `addEventListener`. It is a local registration, not a wire round trip, so it is
  metered under `cdp.event.subscribe.*` and stays out of `cdp.call.*`, keeping the call family a
  truthful round-trip count. Same failure rules as `measure`; it does not touch `cdp.inflight`.
- `recordRetry(method: String?)` — marks `cdp.call.retries.<method>`; `null` (the failure did
  not come from an instrumented CDP call) is ignored.
- `recordDroppedEvent(event: String)` — marks `cdp.event.dropped.<event>`.
- `inflight` — process-wide `AtomicInteger`, also the gauge source.

Name/code rules:

- `method` is the raw CDP method (`Page.navigate`), or `Domain.event` for an event
  subscription (`Page.documentOpened`), which goes to its own family. A name that does not match
  `Domain.name` is folded into `other` so external input cannot create unbounded metrics.
- `code` is the CDP error code when present (`CDPReturnError.errorCode`, non-negative
  `ChromeRPCException.code`), `timeout` for a coroutine timeout, otherwise the exception simple
  name (`ChromeIOException`, `ChromeRPCException`). A non-timeout cancellation is not a failure:
  it counts in duration/total only.
- No engine/session branch.

### 4.2 Instrumentation points

- `DirectChromeProtocol`: all six sites above go through `CdpMetrics.measure` /
  `measureEventListener`. No other behavior change.
- `RobustRPC.invokeWithRetry`: before re-executing the block, call
  `CdpMetrics.recordRetry(cdpMethod)` where `cdpMethod` is searched through the cause chain, so a
  wrapped driver exception is still attributed. This covers the `RobustRPC` loop only; handler
  local retry loops (AX cache waits, isolated-world creation, reconnect re-enable) are not
  counted, which makes the meter a lower bound. Retry semantics are unchanged.
- `EventDispatcher.reportUndecodableEvent`: also call `CdpMetrics.recordDroppedEvent(name)`.
  `CdpEventMetrics` keeps its registry-independent total.

### 4.3 Bridge to `MetricsSystem`

`pulsar-browser` cannot depend on `pulsar-skeleton` (skeleton depends on browser), so the
registry is pushed down:

- `MetricsSystem.start()` installs `CdpMetrics` into `defaultMetricRegistry` **only when
  `metrics.enabled` is true** (same switch as the reporters).
- `MetricsSystem.doClose()` releases that install (`uninstall(registry)`), restoring the
  zero-overhead path once the last owner closes.
- No `SharedMetricRegistries` usage, no new dependency (`metrics-core` is already a dependency).

## 5. Acceptance criteria

- Six `remoteDevTools` sites are covered, including `addEventListener`.
- Unit tests: normal call / throwing call / cancelled coroutine / timeout all leave
  `cdp.inflight` at its baseline and increment `duration` and `total` together; a plain
  cancellation is not an error, a timeout is.
- Disabled (never installed, or after `uninstall`): no metric is created or incremented.
- Installed metrics are visible to the existing Slf4j reporter: they live in
  `MetricsSystem.defaultMetricRegistry` and contain no `._.` shadow symbol; a test exercises the
  `MetricsSystem.start()` / `close()` bridge.
- `cdp.call.retries` and `cdp.event.dropped` are observable through their public hooks.
- External method/event names are folded into `other` instead of creating unbounded metrics.
- No new dependency, no new high-noise log line.
- `./mvnw test -pl pulsar-core/pulsar-browser` and `./mvnw test -pl pulsar-core/pulsar-skeleton`
  pass.

## 6. Out of scope

- OpenTelemetry spans, per-session (`sessionId`) dimensions, Micrometer export.
- Reworking `ChromeDevToolsImpl` to publish into `MetricsSystem` directly (its
  `SharedMetricRegistries` metrics stay as they are).
- Retry policy changes: retries stay exactly where and how they are today.
