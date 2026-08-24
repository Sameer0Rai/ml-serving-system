# Project plan: multi-tenant ML serving gateway

A model-serving gateway that fronts two deliberately mismatched models —
a fast fine-tuned classifier and a slow tiny LLM — with the production
concerns a real serving platform needs: auth, rate limiting, admission
control, fair queueing, caching, routing/versioning, resilience, metering,
and dynamic batching. The batching engine is the flagship feature.

## The two models

**Fast path — fine-tuned classifier.** `sentence-transformers/all-MiniLM-L6-v2`
(22M params), fine-tuned for Banking77 intent classification (77 fine-grained
support intents). Exported to ONNX, quantized to int8. Target: ~15–40ms/item
on CPU, with batch-of-32 costing nowhere near 32x batch-of-1 — that gap is
the entire justification for dynamic batching.

**Slow path — tiny generative model.** `Qwen2.5-0.5B-Instruct` or
`SmolLM2-360M` as GGUF Q4, served by `llama.cpp`. ~350MB, ~10–20 tok/s on
2 ARM cores. Deliberately slow so queueing, timeouts, admission control, and
SSE streaming are real problems, not theoretical ones.

Two models with different SLOs on shared infrastructure is exactly the
tension a serving platform exists to resolve.

## Gateway features (Spring Boot WebFlux)

- **API keys + tenants** — hashed in Postgres, prefix-indexed lookup, cached
  in Redis with a short TTL.
- **Distributed rate limiting** — token bucket in Redis via a Lua script so
  check-and-decrement is atomic. Per-tenant tier limits (rpm + tokens/min).
- **Admission control** — reject with 429 + Retry-After when the queue is
  deeper than N, derived from Little's Law (serve 20 rps, 2s latency budget
  ⇒ queue depth past ~40 already breaks the SLO; shed rather than accept
  work that will fail anyway).
- **Fair queueing** — weighted round-robin across tenants so one tenant
  can't starve everyone else. The single most differentiating feature here;
  almost nobody builds this in a side project.
- **Response cache** — SHA-256 of (model, version, input, params) → Redis
  with TTL, hit rate reported.
- **Model registry + routing** — `model: "triage-v3"` resolves through
  Postgres to a worker pool. Version pinning, A/B splits (consistent hash on
  tenant ID), shadow mode (mirror to a candidate, compare, don't serve).
- **Resilience** — Resilience4j circuit breaker per worker pool, deadline
  propagation, retries with jittered backoff, graceful degradation to the
  smaller model when the LLM pool saturates.
- **Metering** — async request logs to Postgres (tokens in/out, latency,
  cache hit, model version, cost units) powering a usage dashboard.
- **SSE streaming** for the LLM path, proxied through WebFlux unbuffered.

## The batcher

Inside the Python worker: an `asyncio.Queue` and a loop that pulls up to
`MAX_BATCH` items or waits `MAX_WAIT_MS`, whichever comes first, then runs
one forward pass and fans results back to the waiting futures.

Two knobs, one tradeoff: as `MAX_WAIT_MS` rises, throughput climbs and p50
latency worsens. There's a knee in that curve — finding and explaining it
is the core system-design story (same shape as Nagle's algorithm, DB group
commit, Kafka log batching). If an interviewer asks one question about this
project, it should be this one.

## Deployment

**Primary: one Oracle Cloud Always Free ARM VM**, everything in Docker
Compose (Caddy → gateway → workers → Redis → Postgres → Prometheus/Grafana).
Note: Always Free Ampere A1 allowance drops to 2 OCPUs / 12 GB effective
2026-06-15, enforced from 2026-08-18 — plan for that ceiling, and expect
regional A1 capacity (especially India regions) to be flaky; script a retry
loop or fall back to Singapore as home region.

**Fallback if Oracle capacity is unavailable** — split across managed free
tiers: Render (gateway, sleeps when idle), Hugging Face Spaces (workers,
sleeps), Neon or Supabase (Postgres, permanent free tier — not Render's,
which deletes Postgres after 30 days), Upstash (Redis, command-count cap),
Grafana Cloud (metrics, series limits).

Every free tier has exactly one catch: it sleeps, it meters, or you operate
it. Oracle is the "you operate it" option, which fits a project whose whole
point is operating things.

**Benchmarking caveat**: run real load tests on a pinned, dedicated
environment (the Oracle VM idle otherwise, or a laptop with fixed CPU
affinity) and publish those numbers with methodology. Treat any free-tier
public URL as a "yes it's live, here's a key" demo only — cold starts make
live demos look broken and free-tier hosting won't produce credible numbers.

## Build order

1. **Week 1** — Fine-tune MiniLM (Banking77), export ONNX int8, FastAPI
   worker with no batching. k6 baseline p50/p95/p99.
2. **Week 2** — Spring Boot gateway: API keys, tenants, routing, Postgres
   schema, request logging. One end-to-end path working.
3. **Week 3** — Redis token bucket + Lua, response cache, quota
   enforcement. Re-measure.
4. **Week 4** — The batcher. Sweep `MAX_WAIT_MS` x `MAX_BATCH`, generate the
   throughput/latency curve.
5. **Week 5** — llama.cpp worker, SSE streaming, admission control, fair
   queueing, circuit breaker + fallback. Chaos test: kill a worker mid-load,
   show the breaker opening.
6. **Week 6** — Prometheus/Grafana dashboard, small React admin page
   (tenants, keys, usage, model versions), deploy to Oracle, README with
   architecture diagram and benchmark table.

## Status

- [x] Repo scaffolded: `gateway/`, `workers/fast-path/`, `workers/slow-path/`,
      `infra/`, `load-test/k6/`.
- [x] Week 1 pipeline built and verified end-to-end:
  - `train.py` fine-tunes MiniLM on Banking77, loaded directly from the
    PolyAI-LDN GitHub CSVs (not `datasets.load_dataset`, which requires
    `trust_remote_code=True` to run PolyAI/banking77's Hub loading script —
    avoided on purpose). `--stub` skips training and just saves the
    pretrained encoder + a fresh classification head, to prove the pipeline
    without waiting on a training run.
  - `export_onnx.py` exports a checkpoint to ONNX and quantizes it to int8
    (`optimum` 2.x + `onnxruntime`). Verified: 91.1 MB fp32 -> 23.1 MB int8.
  - FastAPI worker (`app/main.py`, `app/model.py`) loads the int8 model and
    serves `/v1/classify`. Verified live: ~26ms per request, correct
    Banking77 label names returned (near-uniform ~1.3% confidence, as
    expected for the untrained stub).
  - k6 baseline captured: **672.6 req/s, p50 28ms, p95 43ms, 0% errors**
    (20 VUs, 30s, no batching). Full writeup:
    [load-test/results/week1-baseline.md](../load-test/results/week1-baseline.md).
  - **Real fine-tune done (post-plan hardening, not Colab GPU — see
    choices.md).** First pass: `--epochs 4`, 27 min, `eval_accuracy: 0.5432`
    — real and pipeline-proving, but the loss curve was still declining
    smoothly at the very last logged step with no plateau, meaning 4 epochs
    simply wasn't enough budget. Sameer asked for better; re-ran with
    `--epochs 16 --warmup-ratio 0.1` (91 min): **`eval_accuracy: 0.8854`**,
    `eval_loss: 0.742` — in line with published Banking77 baselines (~90%+).
    Re-exported via `export_onnx.py`: 91.1 MB fp32 → 23.1 MB int8, same
    shape both times. Verified qualitatively, not just the aggregate number
    — 6 of 7 real test queries landed on exact or near-exact intent labels
    ("I lost my card" → `lost_or_stolen_card`, "Can I get a refund for a
    duplicate charge?" → `transaction_charged_twice`, both high-confidence);
    the one miss ("card declined at checkout") also scored notably lower
    confidence (0.22 vs. 0.45–0.80 for the correct ones) — reasonable
    calibration, not random guessing dressed up as a wrong answer.
  - **Then swapped to CLINC150** (Sameer: "88.5% is good... can we train it
    on something more"). `--dataset clinc150 --epochs 16 --warmup-ratio
    0.1` (95 min): **`eval_accuracy: 0.8795`** on 151 classes (150 intents
    across 10 domains — banking, travel, utilities, small talk, etc. —
    plus an explicit `oos` out-of-scope class), essentially matching
    Banking77's 88.5% despite a much harder problem. `train.py` now takes
    `--dataset {banking77,clinc150}`; both loaders live side by side.
    Verified live: 7/7 real queries across banking, weather, alarms,
    travel, food, and small-talk domains resolved to exact/near-exact
    labels with 0.83–0.96 confidence; 3/3 genuinely nonsensical queries
    ("purple elephants dance sideways on Tuesdays") correctly classified
    `oos`. `models/clinc150-minilm-onnx-int8` is now the worker's default
    (`MODEL_DIR`); `banking77-intent-v1` retired from the registry
    (`003_clinc150.sql`) since one worker process serves one model, and
    leaving both registered would have let `banking77-intent` resolve
    successfully while silently returning CLINC150 predictions under the
    wrong label. Full diagnosis of two real problems hit along the way
    (broken IPv6 routing to raw.githubusercontent.com, and a
    double-backgrounding mistake in how the training run was tracked) in
    choices.md.
- [x] Week 2 gateway core built and verified end-to-end:
  - Postgres schema (`infra/postgres/001_schema.sql`, auto-applied via
    `docker-entrypoint-initdb.d`): `tenants`, `api_keys` (hashed, prefix-indexed),
    `model_versions` (alias = version pin, family + `is_default` = default
    routing; `weight`/`status` columns reserved for Week 5 A/B/shadow),
    `request_logs`.
  - API key auth (`ApiKeyAuthFilter`): `Authorization: Bearer <key>` on every
    `/v1/**` request, SHA-256 hash + indexed prefix lookup, constant-time
    compare. Verified: missing/wrong key -> 401, valid demo key -> through.
  - Model registry + routing (`ModelResolver`): exact alias or bare family
    name both resolve correctly against Postgres; worker location comes
    from `gateway.worker-pools` config, not the DB, so deployments don't
    need schema changes for new hostnames.
  - End-to-end proxy (`PredictController` + `WorkerProxyService`):
    `POST /v1/predict` with `{"model": ..., "texts": [...]}` authenticates,
    resolves the model, proxies to the fast-path worker's `/v1/classify`
    over `WebClient`, and returns a combined response (gateway-resolved
    alias, worker's own model_version, both latencies). Verified live
    against the real Week 1 worker for both a default-family request and a
    version-pinned one; unknown model correctly returns 404.
  - Metering (`MeteringService`): async fire-and-forget insert into
    `request_logs` via `Schedulers.boundedElastic()`, never blocks the
    response. Verified: 3 real requests (two 200s, one 404) each produced
    the correct row; the two auth-rejected 401s correctly produced none.
  - R2DBC used throughout (not JDBC/JPA) to keep the WebFlux stack
    non-blocking end to end. Full rationale for this and every other Week 2
    call in `choices.md`.
- [x] Week 3 rate limiting, caching, and re-measure built and verified:
  - Redis token-bucket rate limiting via a Lua script (`token_bucket.lua`)
    for atomic check-and-decrement, keyed per tenant, capacity/refill from
    the tenant's tier (`gateway.rate-limits` config: free 60rpm, pro
    120000rpm). Verified under real concurrency, not just trusted: a burst
    against a 60rpm key let ~64 through before 429s (60 capacity + real
    refill during the burst), each 429 carrying a correct `Retry-After`
    header.
  - Response cache (Redis, JSON, default 300s TTL), keyed on the
    *resolved* model alias + input texts so version-pinned and
    default-family requests share an entry when they resolve the same way.
    Measured 99.7% hit rate on the repeating-query re-measure load, hits
    averaging 19.19ms vs 50.20ms for misses.
  - Quota enforcement scoped to mean the tier-based rate limits above
    (see choices.md for why a separate longer-window quota wasn't built
    yet — no real token volume exists to enforce one against until the
    Week 5 LLM path lands).
  - Re-measured against the Week 1 raw-worker baseline: gateway adds ~27%
    throughput reduction and ~11-12ms at p50/p90/p95, attributed to the
    per-request Postgres + Redis round trips auth/routing/caching now
    require. Full numbers and methodology:
    [load-test/results/week3-gateway.md](../load-test/results/week3-gateway.md).
- [x] Week 4 dynamic batcher built and swept:
  - `workers/fast-path/app/batcher.py`: single `asyncio.Queue` consumer
    pulls up to `max_batch` items or whatever arrived within
    `max_wait_ms`, one ONNX forward pass over the concatenated texts,
    results fanned back via `asyncio.Future`. Runtime-reconfigurable via
    `POST /admin/batch-config` / `GET /admin/batch-stats` (no restart
    needed) so `load-test/sweep.py` could try 24+ combinations against one
    running process.
  - Swept 100 VUs x {8, 32, 128} batch ceilings x {0,1,2,5,10,25,50,100}ms
    wait (24 runs), plus a 20 VU x batch=32 comparison (8 runs) at the
    exact concurrency of the Week 1/3 baselines.
  - **Finding**: `max_wait_ms=0` (no real batching) is *worse* than no
    batcher at all -- the single-consumer loop trades away the thread-pool
    concurrency FastAPI had before, and only earns it back once batches
    actually form.
  - **Finding**: `max_wait_ms=1` already flips this -- 20 VUs: 694 req/s
    (beats the 672.6 req/s unbatched baseline) at p50 27.31ms (matches the
    28.25ms baseline); 100 VUs: 965 req/s (+44% over baseline).
  - **Finding (the knee)**: past the point where a batch already contains
    every request currently in flight, more waiting is pure loss --
    throughput and latency both get worse together, not a clean tradeoff.
    The knee's location tracks available concurrency (confirmed: achieved
    batch size caps exactly at the VU count), not a fixed `max_wait_ms`
    value.
  - Full writeup, both data tables, and the practical reading:
    [load-test/results/week4-sweep.md](../load-test/results/week4-sweep.md).
    Interactive throughput/latency chart:
    published as a Claude Artifact (see chat history for the link; not a
    stable in-repo URL).
  - Worker defaults left at `BATCH_MAX_SIZE=16` / `BATCH_MAX_WAIT_MS=10`
    (env vars) after the sweep -- inside the empirically safe 1-10ms zone.
- [x] **Week 5** — llama.cpp slow path, SSE, admission control, fair
      queueing, resilience. Detailed breakdown:
  - [x] **Slow-path worker** (`workers/slow-path/`). Built with
    `llama-cpp-python` in-process (not a standalone `llama-server`),
    mirroring `workers/fast-path`'s shape (`/healthz`, `POST /v1/generate`).
    Serving `Qwen2.5-0.5B-Instruct-GGUF` (Q4_K_M, 469MB) via
    `LlamaGenerator` (`app/model.py`); the blocking `llama_cpp` call is
    bridged to async SSE by a dedicated thread + `asyncio.Queue` per
    generation (`app/streamer.py`) — new code, not a reuse of the Week 4
    batcher, since there's no cross-request batching here (concurrency
    ceiling ~1). See choices.md for the llama-cpp-python-on-Windows
    install workaround (a prebuilt CPU wheel index, since the default
    PyPI sdist fails to extract on Windows).
  - [x] **SSE streaming.** Worker emits a small custom event schema
    (`{"token", "index"}` per token, a terminal `{"done", "model_version",
    "latency_ms", "tokens_generated"}`) over `text/event-stream`. Gateway
    proxies via `WebClient.exchangeToFlux(...)` (`WorkerProxyService.generate`)
    and re-emits its own SSE stream from `GenerateController`. Verified
    live with `curl -N`: real incremental token-by-token delivery, not
    buffered. **Fixed in Week 6** — the gateway's chunked response was
    missing its terminating chunk for strict clients (Python's `requests`,
    k6); root cause was a reactive-composition bug in `ApiKeyAuthFilter`
    (a `switchIfEmpty` chained after `chain.filter(exchange)`'s `Mono<Void>`
    fired unconditionally on every request, not an R2DBC/Netty interaction
    as first suspected). See choices.md ("RESOLVED: the SSE
    terminating-chunk bug...") for the full diagnosis and verification
    (real `requests` client + k6 both now complete cleanly, 0% failures).
  - [x] **Admission control.** `AdmissionControlService`: per-pool
    `AtomicInteger`, N from Little's Law
    (`gateway.admission-control.<pool>.{target-rps,latency-budget-seconds}`,
    e.g. fast-path N=40, slow-path N=8), 429 + `Retry-After` before the
    fair queue is even entered. Verified live: a concurrent burst against
    slow-path produced real `429`s once demand exceeded N — see
    [load-test/results/week5-chaos.md](../load-test/results/week5-chaos.md).
  - [x] **Fair queueing.** `FairQueueGate`: Deficit Round Robin (not plain
    WRR — see choices.md for why the deficit counter matters under a
    scarce concurrency cap) across per-tenant waiter queues, gated by a
    per-pool concurrency cap (`gateway.fair-queue.pools.<pool>.concurrency`,
    tier weights via `gateway.fair-queue.tier-weights`). Implemented as a
    hand-rolled `ReentrantLock`-guarded structure (no idiomatic Reactor
    primitive for weighted fairness-by-key exists); a Plan-agent design
    review caught and fixed several correctness issues before
    implementation (sink completion outside the lock, cancellation
    cleanup, a `publishOn` hop after dispatch) — see choices.md.
  - [x] **Resilience4j circuit breaker** (`resilience4j-reactor` +
    `-spring-boot3`), one named instance per worker pool, wrapping every
    `WorkerProxyService` call via `WorkerCallPipeline`. Verified live: a
    killed slow-path worker drove the breaker CLOSED → OPEN (captured via
    `/actuator/circuitbreakers`), and restarting the worker plus waiting
    out the open-state window drove it OPEN → HALF_OPEN → CLOSED — full
    cycle in
    [load-test/results/week5-chaos.md](../load-test/results/week5-chaos.md).
  - [x] **Deadline propagation.** Gateway computes an absolute deadline
    (`gateway.deadline.<pool>.timeout-ms`) and sends it as
    `X-Deadline-Epoch-Ms`; the worker checks it before starting generation
    and returns 504 immediately if already expired. Verified directly
    against the worker: an already-expired deadline returns 504 with zero
    tokens generated.
  - [x] **Retries with jittered backoff.** Plain `reactor.util.retry.Retry`
    (not a separate resilience4j module — see choices.md), 2 attempts,
    50-250ms jittered backoff, wrapping a single circuit-breaker-guarded
    call (not the reverse) so the breaker sees every attempt individually.
    Excludes `CallNotPermittedException`, expired deadlines, and — for the
    streaming path — anything after the first token has already reached
    the client.
  - [x] **Graceful degradation**: option (a) — a canned, deterministic
    message with `degraded: true` at HTTP 200 when the circuit breaker is
    open, not (b) fast-path fallback (wrong task shape) or (c) a second
    LLM (unnecessary machinery). Reasoning and the metering column
    (`request_logs.degraded`) in choices.md; live evidence in
    [load-test/results/week5-chaos.md](../load-test/results/week5-chaos.md).
  - [x] **Chaos test.** Killed the slow-path worker mid-session, captured
    real failure → circuit-open → degraded-response → recovery → circuit-close,
    plus the admission-control shedding and deadline-propagation checks,
    all with real captured output (not described behavior):
    [load-test/results/week5-chaos.md](../load-test/results/week5-chaos.md).
- [ ] **Week 6** — Observability, admin UI, Oracle deploy, final writeup.
      Detailed breakdown:
  - [x] **Prometheus metrics.** Gateway: `micrometer-registry-prometheus` +
    `resilience4j-micrometer` (circuit breaker state, automatic) +
    `/actuator/prometheus`, plus custom counters for rate-limit rejections
    (`gateway_ratelimit_rejections_total`, by tier) and per-tenant/model/
    status/cache-hit/degraded request counts (`gateway_requests_total`).
    `management.metrics.distribution.percentiles-histogram.http.server.requests`
    enabled so latency percentiles are real histogram quantiles, not just
    an average. Workers: `prometheus_client` `/metrics` — fast-path exposes
    batch-size distribution and live queue depth (the two numbers the
    Week 4 sweep showed actually matter), slow-path exposes generation
    latency, tokens-per-request, and in-flight count. Verified live: all
    three `/metrics`/`/actuator/prometheus` endpoints return real data
    after real requests.
  - [x] **Grafana dashboard.** `prometheus` + `grafana` added to
    `infra/docker-compose.yml`, scraping `host.docker.internal` (this
    project's workflow runs the gateway/workers on the host, not as
    containers — see choices.md). Dashboard provisioned automatically
    (`infra/grafana/dashboards/ml-gateway.json`, 8 panels): request rate,
    gateway latency percentiles, fast-path latency + batch size + queue
    depth, slow-path generation latency, cache hit rate, rate-limit
    rejections, and circuit breaker state. Verified live: Prometheus
    `/api/v1/targets` shows all three targets `up`, and the dashboard is
    reachable via the Grafana API with real series data.
  - [x] **Small React admin page** (tenants, keys, usage, model
    versions). New gateway endpoints (`com.gateway.app.adminapi`) under
    `/api/admin/**`: list/create tenants, list/create/revoke API keys
    (plaintext key shown exactly once, at creation), list/create/update
    model versions (default-swap handled via a query that clears the old
    default first, respecting the `idx_model_versions_family_default`
    partial unique index), and a usage aggregate endpoint (per-tenant
    request count, avg latency, cache-hit/error/degraded rates from
    `request_logs`). Gated by `AdminAuthFilter` (HTTP Basic,
    `gateway.admin.*`) — a separate credential from tenant API keys, per
    the plan's explicit call-out. `admin-ui/`: Vite + React + TypeScript,
    tab navigation (no router needed for four areas), plain `fetch`
    wrapper (`src/api.ts`). Verified live end-to-end: real CRUD calls
    against the running gateway returned real data (including 14,923
    real requests in the usage summary, from this session's own load
    testing); a genuine CORS-preflight bug (`AdminAuthFilter` rejecting
    the browser's OPTIONS preflight before `CorsWebFilter` could answer
    it) was found and fixed, not just assumed away — see choices.md.
  - [ ] **Deploy to Oracle Cloud.** **Blocked on Sameer** — needs his own
    Oracle Cloud account and an Always Free Ampere A1 VM; capacity in
    home regions (especially India) has been unreliable historically (see
    the Deployment section above), so this step may need a retry script
    or a fallback region (Singapore) chosen up front. Cannot be done
    autonomously from an assistant session — no Oracle account exists to
    provision against. Once provisioned: Caddy for automatic TLS in front
    of the full `docker-compose` stack.
    - [x] The Week 2/3 container-networking caveat is resolved:
      `gateway/src/main/resources/application-docker.yml` (a Spring
      profile, activated via `SPRING_PROFILES_ACTIVE=docker`) overrides
      the R2DBC/Redis/worker-pool URLs to compose service names. Found
      and fixed a second, previously-undiscovered gap along the way — the
      gateway had no `Dockerfile` at all, so `docker compose up --build`
      had never actually worked for it in any prior week. Verified live:
      the entire stack (`postgres`, `redis`, `fast-path`, `slow-path`,
      `gateway`, `prometheus`, `grafana`) builds and runs together with
      `docker compose up --build`, and `/v1/predict`, `/v1/generate`
      (real SSE), and `/api/admin/tenants` all returned correct real
      responses purely container-to-container, no host processes
      involved. See choices.md.
    - [ ] Still needed once an Oracle VM exists: point the compose
      stack's public-facing pieces at it, add Caddy for automatic TLS,
      and do a real network-latency/capacity sanity check on the actual
      Ampere A1 hardware (this session's verification was all on the dev
      machine).
  - [x] **Final README pass.** Architecture diagram (request flow through
    auth → rate limit → cache → routing → worker, both paths, ASCII —
    see README.md) and a consolidated benchmark table pulling the
    headline numbers from all `load-test/results/*.md` files into one
    place, with the Week 4 batcher-vs-unbatched-baseline comparison
    called out as the number worth reading carefully.

## Post-plan hardening (beyond the 6-week build order above)

The original build order above is complete except deploying to Oracle
(blocked on Sameer's account, not on remaining work). Everything below is
follow-on hardening against the gaps an initial project analysis surfaced
(no tests, one real unresolved bug) — not new scope, no architecture
changes, just making the existing plan's claims actually true:

- [x] **Fixed the SSE terminating-chunk bug** left open from Week 5 (see
  choices.md, "RESOLVED: the SSE terminating-chunk bug...") — root cause
  was a reactive-composition bug in `ApiKeyAuthFilter`, not R2DBC/Netty
  timing as first suspected.
- [x] **First gateway test suite** — 30 tests across auth, model
  resolution, admission control, fair queueing, and the resilience
  pipeline (see choices.md, "First real test suite...").
- [x] **First worker test suites** — 31 tests across `fast-path`'s
  `DynamicBatcher` and `slow-path`'s `TokenStreamer` (see choices.md,
  "Second test suite...").
- [x] **admin-ui tests** — 12 vitest tests covering `api.ts`; also found
  and fixed a real, previously-undiscovered break in `npm run build`
  (`erasableSyntaxOnly` unsupported by the pinned TypeScript 5.7.2 — see
  choices.md, "Third test suite...").
- [x] **CI** — `.github/workflows/ci.yml`, one job per component.
- [x] **Admin API tests** — 17 more gateway tests (`AdminControllerTest`,
  `AdminAuthFilterTest`); gateway now at 47 tests total.
- [x] **Real Banking77 fine-tune, then re-tuned to 88.5%** — see the Week 1
  status entry above.
- [x] **Swapped fast-path to CLINC150** — 150 intents across 10 domains
  (not just banking) plus an explicit out-of-scope class; 87.95% eval
  accuracy despite being a much harder 151-way problem. `banking77-intent-v1`
  retired from the registry (`003_clinc150.sql`) since the worker only
  serves one model at a time — see choices.md, "Going beyond Banking77...".
- [x] **A/B splits + shadow mode** — `ModelResolver` now resolves a bare
  family name to whichever `status='active'` member(s) exist: one candidate
  behaves exactly as before, multiple split traffic by `weight` via
  `ABSplitSelector` (splitmix64 hash of tenant ID → deterministic, sticky
  per tenant, weight-proportional in aggregate). `status='shadow'` members
  are surfaced separately and mirrored to (fire-and-forget, classification
  only) by `ShadowTrafficService`, never selected as the primary response.
  Exact alias pins bypass both entirely. Verified live end-to-end through
  the real gateway, not just unit tests — see choices.md, "A/B splits and
  shadow mode, for real...".
- [x] **`MeteringService`/`RateLimiterService` tests** — reconsidered the
  "needs real Redis/Postgres" call from the first test-suite entry above;
  both are legitimately unit-testable against mocked boundaries the same
  way every other gateway test in this project is. 10 more tests; gateway
  now at 66 tests total.

## Resume bullets this is designed to produce

- Cut p99 latency from Xms to Yms and raised sustained throughput from A to
  B rps by implementing dynamic request batching with a tuned N-ms
  accumulation window.
- Enforced per-tenant token-bucket rate limits atomically across instances
  via Redis Lua, sustaining N rps with zero limit violations under
  concurrent load.
- Achieved N% cache hit rate on a normalized-input response cache, reducing
  worker CPU time by N%.
- Maintained N% availability during induced worker failures using circuit
  breaking with automatic fallback to a quantized model.
