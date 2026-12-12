# CDP call-level metrics

`pulsar-browser` instruments every CDP call that goes through `DirectChromeProtocol`, so an
upper layer can answer: how many CDP round trips did one action take, how long did they take,
how many failed and how many were retried. The metrics are Codahale counters registered in
`MetricsSystem.defaultMetricRegistry` — the same registry the Slf4j reporter reads.

## Metrics

Codahale has no tag support, so the dimension is part of the metric name.

| Metric | Type | Dimension | Meaning |
|---|---|---|---|
| `cdp.call.duration.<method>` | Timer | `method` | one instrumented call, start to result (see below) |
| `cdp.call.total.<method>` | Meter | `method` | number of calls (same count as the timer) |
| `cdp.call.errors.<method>.<code>` | Meter | `method`, `code` | failed calls and their failure type |
| `cdp.call.retries.<method>` | Meter | `method` | retries performed by the `RobustRPC` loop |
| `cdp.inflight` | Gauge | — | CDP calls currently in flight |
| `cdp.event.subscribe.duration.<name>` | Timer | `name` | `addEventListener` registration time |
| `cdp.event.subscribe.total.<name>` | Meter | `name` | number of event subscriptions |
| `cdp.event.subscribe.errors.<name>.<code>` | Meter | `name`, `code` | failed subscriptions |
| `cdp.event.dropped.<event>` | Meter | `event` | events dropped because they could not be decoded |

`method` is the CDP method (`Page.navigate`, `DOM.querySelectorAll`, ...). A name that does not
match `Domain.name` is folded into `other`, so an arbitrary `executeCdpCommand` argument or a
malformed wire event cannot create unbounded metrics.

`duration` covers the whole instrumented block: request serialization, the wire round trip and
response deserialization. For large responses (`DOMSnapshot.captureSnapshot`) decoding dominates
the number, so do not read it as pure network time. The timer snapshot carries the usual
percentiles (P50/P99) and the Slf4j reporter prints them.

`code` is the CDP error code when the protocol supplied one (`CDPReturnError.errorCode`, e.g.
`-32000`, or a non-negative `ChromeRPCException.code`), otherwise the exception simple name
(`ChromeIOException`, `ChromeRPCException`). A timeout is reported as `timeout`; a cancelled
caller that is not a timeout is not a failure at all — the call is counted in `duration` /
`total`, but no `errors` meter is marked.

### Event subscriptions

`addEventListener` is a local registration, not a wire round trip, so it is metered under
`cdp.event.subscribe.*` (`Page.documentOpened`, ...) and deliberately stays out of `cdp.call.*`.
It also does not touch `cdp.inflight`, which only counts real in-flight calls.
`cdp.call.total.*` therefore only counts real CDP calls and can be used directly as a
round-trip count.

## Enabling

The instrumentation is off by default and is installed by `MetricsSystem`:

```properties
metrics.enabled=true
```

`MetricsSystem.start()` installs it into `defaultMetricRegistry`; `close()` releases it. The
install is reference counted: several `MetricsSystem` instances can share the static registry,
and the last one to close turns recording off. While disabled, `CdpMetrics.measure` is inlined
down to a single volatile read and a direct call of the block: no object allocation, no extra
suspension point. Metric writes are also isolated with `runCatching`, so a metric registry
problem can never break or replace a CDP call.

## Consuming by difference

All metrics are process wide (`shared=true`), not per session, because the base library has no
session concept. A tool action therefore measures its CDP cost by taking two samples of the
same counter around the action and subtracting:

```text
roundTrips = cdp.call.total.Page.navigate(after) - cdp.call.total.Page.navigate(before)
elapsed   = cdp.call.duration.Page.navigate(after) - cdp.call.duration.Page.navigate(before)
```

When several sessions run concurrently, their calls add to the same counters, so the difference
is an upper bound that includes the other sessions' traffic. Use `cdp.inflight` to tell
"queueing" from "slow round trip": a high in-flight count while durations stay flat means calls
are waiting, not that the browser is slow.

## Retries

`cdp.call.retries.<method>` is marked by `RobustRPC`, the retry loop that wraps driver actions.
It re-executes an action when the failure came from an instrumented CDP call and carries that
method (`ChromeDriverException.cdpMethod`, also found inside wrapping exceptions).

This is a lower bound on retries:

- retry loops that are local to a handler (AX cache waits, isolated-world creation, reconnect
  re-enable) do not re-run `RobustRPC.invokeWithRetry` and are not counted;
- one retry re-executes the whole action block, so one `retries` mark can correspond to several
  `cdp.call.total` increments.

Retry policy itself is unchanged.

## Scope

- Per-session dimensions and OpenTelemetry spans are out of scope; the upper layer takes
  differences per action instead.
- `ChromeDevToolsImpl`'s own counters (`c.i.BasicDevTools.*`) still go to
  `SharedMetricRegistries`; they are not part of this contract.
