# Week 3 re-measure: gateway overhead, cache effect, rate limiter correctness

## Methodology

- Target: `POST /v1/predict` on the gateway (auth + Postgres-backed model
  resolution + Redis response cache + Redis token-bucket rate limit, then
  proxied to the same fast-path worker used for the Week 1 baseline).
- Load: k6, `--vus 20 --duration 30s`, same 8-text sample pool as
  `load-test/k6/baseline.js` (`load-test/k6/gateway.js`), using the
  **pro-tier** demo key (120,000 rpm) so the rate limiter doesn't interfere
  with the throughput/latency numbers below -- the limiter's own
  correctness is verified separately.
- Same machine, same worker, same stub checkpoint as the Week 1 baseline;
  only the gateway sits in front now.

## Throughput / latency vs. the Week 1 raw-worker baseline

| Metric | Week 1 (worker only) | Week 3 (through gateway) | Delta |
|---|---|---|---|
| Throughput | 672.6 req/s | 490.8 req/s | -27% |
| p50 | 28.25 ms | 39.19 ms | +11 ms |
| p90 | 39.25 ms | 50.67 ms | +11 ms |
| p95 | 43.27 ms | 54.92 ms | +12 ms |
| max | 160.75 ms | 415.52 ms | -- |
| Error rate | 0.00% | 0.00% | -- |

The added ~11-12ms at every percentile is the cost of everything the
gateway now does per request that the raw worker didn't: API-key lookup
+ tenant fetch (2 Postgres round trips), a Redis round trip for the rate
limiter, a Redis round trip for the cache check, model resolution
(1 Postgres round trip), and the extra network hop from gateway to worker
instead of hitting the worker directly. None of that is batched or cached
yet at the auth/routing layer itself -- Week 4's batcher targets the
worker's inference cost specifically, not this.

## Cache effect

Because the load test cycles through only 8 fixed sample texts, the
response cache saturates almost immediately: of 14,760 logged requests,
41 were cache misses (the first handful of unique texts, plus a few racing
concurrent first-hits before the first result was cached) and 14,719 were
cache hits -- a **99.7% hit rate** for this workload shape.

| | count | avg latency |
|---|---|---|
| Cache miss (real worker call) | 41 | 50.20 ms |
| Cache hit (Redis only, no worker call) | 14,719 | 19.19 ms |

A cache hit is roughly 2.6x faster than a miss even though it still pays
full auth + rate-limit + model-resolution overhead -- only the worker call
itself is skipped. This workload (a small, repeating set of queries) is the
best case for this cache; a production traffic mix with mostly-unique text
would see a much lower hit rate. That's expected and fine -- the cache
exists for the repeating-query case, not as a substitute for the batcher.

## Rate limiter correctness under concurrency

Verified directly rather than just trusted: burst-posted rapid sequential
requests against the **free-tier** demo key (60 rpm = 60-token capacity,
1 token/sec refill).

- A ~70-request burst let 64 through before 429s started -- consistent with
  a 60-token bucket plus a few tokens refilling during the several seconds
  the burst itself took to send (this is correct token-bucket behavior, not
  a fixed-window counter; a fixed window would have cut off at exactly 60
  regardless of elapsed time).
- A 429 response correctly carries both a `Retry-After` header and a
  matching `retry_after_seconds` field in the JSON body, e.g.
  `Retry-After: 1`, `{"error":"rate limit exceeded","retry_after_seconds":1}`.
- Rejected (429) requests correctly produce **no** `request_logs` row --
  metering only runs for requests that reach the controller, and the rate
  limiter rejects before that.

The check-and-decrement has to be atomic for this to be correct under
concurrency at all: two simultaneous requests for the same tenant reading
the same token count before either writes back would both see capacity
and both get admitted, over-admitting by however many requests raced. The
whole reason `token_bucket.lua` runs as a single Redis script rather than a
GET-then-SET from the gateway is to make that read-check-write indivisible
-- see the comment at the top of
[gateway/src/main/resources/scripts/token_bucket.lua](../../gateway/src/main/resources/scripts/token_bucket.lua).
