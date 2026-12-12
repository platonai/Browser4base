# Tasks — CDP call-level metrics

## T1. Metrics surface
- [x] `ai.platon.pulsar.chrome.metrics.CdpMetrics` with reference-counted `install(registry)` /
      `uninstall(registry)`, force `uninstall()` and `isEnabled`.
- [x] `inline suspend measure(method, block)`: zero allocation when disabled; inflight
      incremented/decremented in `finally`.
- [x] `inline measureEventListener(method, block)`: zero allocation when disabled, no inflight
      (a local registration is not an in-flight call).
- [x] `cdp.call.duration.<method>` timer and `cdp.call.total.<method>` meter updated once per
      call, including failure and cancellation.
- [x] `cdp.call.errors.<method>.<code>` meter; code resolved from `CDPReturnError.errorCode`,
      non-negative `ChromeRPCException.code`, timeout, else the exception simple name; plain
      cancellation excluded.
- [x] `cdp.event.subscribe.duration/total/errors.<name>` family for `addEventListener`, kept out
      of `cdp.call.*` so the call family stays a real round-trip count.
- [x] `cdp.inflight` gauge registered on install, backed by the process-wide counter.
- [x] `recordRetry(method)` → `cdp.call.retries.<method>`; ignores a null method.
- [x] `recordDroppedEvent(event)` → `cdp.event.dropped.<event>`.
- [x] Names that are not `Domain.name` folded into `other` (bounded cardinality).

## T2. Instrumentation
- [x] `DirectChromeProtocol`: `command()`, `command<T>()`, `listCommand`,
      `nestedListCommand`, `onEvent`, `executeCdpCommand` go through `CdpMetrics`.
- [x] `ChromeDriverException.cdpMethod` (nullable) stamped by the protocol wrapper on failure.
- [x] `RobustRPC.invokeWithRetry` records a retry with the failed method found through the cause
      chain; retry semantics unchanged.
- [x] `EventDispatcher.reportUndecodableEvent` also records `cdp.event.dropped.<event>`.

## T3. Registry bridge
- [x] `MetricsSystem.start()` installs `CdpMetrics` into `defaultMetricRegistry` when
      `metrics.enabled` is true; one install per instance.
- [x] `MetricsSystem.doClose()` releases that install; the disabled path stays no-op.

## T4. Tests
- [x] `CdpMetricsTest`: disabled no-op; normal call pairs duration/total and leaves inflight 0;
      throwing call counts an error with its code and leaves inflight 0; cancelled coroutine
      leaves inflight 0 without an error; a timeout counts as `timeout`; retry and dropped-event
      meters; external names folded into `other`; reference-counted install; uninstall stops
      recording; gauge value reflects in-flight work; subscriptions stay out of `cdp.call.*`.
- [x] `DirectChromeProtocolMetricsTest`: all six call sites produce their metrics through a real
      `ChromeDevToolsImpl` over a scripted transport.
- [x] `CdpMetricsBridgeTest` (skeleton): `MetricsSystem.start()` installs into
      `defaultMetricRegistry`, `close()` releases it, no `cdp.*` shadow name.
- [x] `./mvnw test -pl pulsar-core/pulsar-browser` (all tests pass, 0 failures).
- [x] `./mvnw test -pl pulsar-core/pulsar-skeleton` (all tests pass, 0 failures).

## T5. Documentation
- [x] `docs/cdp-call-metrics.md`: call and subscription metric names, meaning, enable switch,
      difference-method consumption, `shared=true` / concurrent-session caveat, retry definition
      (lower bound), timeout/error code mapping.
