# ML Serving Gateway

[![CI](https://github.com/Sameer0Rai/ml-serving-system/actions/workflows/ci.yml/badge.svg)](https://github.com/Sameer0Rai/ml-serving-system/actions/workflows/ci.yml)

A multi-tenant model-serving gateway fronting two models with deliberately
opposite performance profiles — a fine-tuned classifier and a small local
LLM — built with the production concerns a real serving platform needs:
auth, rate limiting, admission control, fair queueing, response caching,
A/B and shadow routing, resilience (circuit breakers, retries, deadline
propagation), dynamic batching, metering, and observability.

The two models exist to make those concerns real, not the other way
around. This is a backend systems project that happens to serve ML models,
not an ML project with a backend bolted on.

## Live demo

**[Try the guided walkthrough ↗](https://sameer0rai.github.io/ml-serving-system/)**
— classify an intent, stream a generation, see what the gateway does under
load, and browse a replica of the admin console, all against the actual
deployed service. Free-tier hosting sleeps after ~15 minutes idle, so
expect a **~50s cold start** on the first request if nothing's hit it
recently — the walkthrough pings the gateway on load to get a head start
on that wait.

The three backend services are also reachable directly. None of them
serve anything at their bare root URL (no landing page — they're API-only
backends) — click through to the linked path below, not the domain
itself:

| Service | URL |
|---|---|
| Gateway | [`/status`](https://ml-serving-system-gateway.onrender.com/status) |
| fast-path worker | [`/docs`](https://ml-gateway-fast-path.onrender.com/docs) (interactive API docs) |
| slow-path worker | [`/docs`](https://ml-gateway-slow-path.onrender.com/docs) (interactive API docs) |

```bash
# Liveness
curl https://ml-serving-system-gateway.onrender.com/status

# Classification, through the full gateway pipeline (auth, A/B routing,
# rate limiting, caching) -- gw_demo_... is a seeded demo key, pro tier
curl -X POST https://ml-serving-system-gateway.onrender.com/v1/predict \
  -H "Authorization: Bearer gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401" \
  -H "Content-Type: application/json" \
  -d '{"model": "clinc150-intent", "texts": ["I lost my card, what do I do?"]}'

# Generation, streamed over SSE (slower -- a ~500M-parameter model on a
# free-tier CPU, expect several seconds per token)
curl -N -X POST https://ml-serving-system-gateway.onrender.com/v1/generate \
  -H "Authorization: Bearer gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401" \
  -H "Content-Type: application/json" \
  -d '{"model": "qwen2.5-0.5b-instruct", "prompt": "Say hello in exactly three words.", "max_tokens": 20}'
```

## Architecture

```mermaid
flowchart TB
    client([Client])
    adminUI([Admin UI — React])

    subgraph GW["Gateway — Spring Boot WebFlux"]
        direction TB
        Auth["ApiKeyAuthFilter"]
        RateLimit["RateLimitFilter<br/>Redis token bucket (Lua)"]
        Resolver["ModelResolver<br/>A/B split + shadow routing"]
        Cache["PredictCacheService"]
        Pipeline["WorkerCallPipeline<br/>AdmissionControl → FairQueueGate → Retry → CircuitBreaker"]
        AdminAPI["Admin API — /api/admin/**"]

        Auth --> RateLimit --> Resolver
        Resolver -->|"/v1/predict"| Cache
        Cache -->|cache miss| Pipeline
        Resolver -->|"/v1/generate"| Pipeline
        Resolver -.shadow mirror, fire-and-forget.-> Pipeline
    end

    FastPath[["fast-path worker<br/>ONNX int8 classifier, dynamic batching"]]
    SlowPath[["slow-path worker<br/>Qwen2.5-0.5B via llama.cpp, SSE streaming"]]

    Postgres[("Postgres<br/>tenants · api_keys · model_versions · request_logs")]
    Redis[("Redis<br/>rate limits · response cache · API-key cache")]
    Prometheus[/Prometheus/]
    Grafana[/Grafana/]

    client -->|"POST /v1/predict or /v1/generate"| Auth
    adminUI --> AdminAPI

    Pipeline --> FastPath
    Pipeline --> SlowPath

    GW --> Postgres
    GW --> Redis
    Prometheus -->|scrapes| GW
    Prometheus -->|scrapes| FastPath
    Prometheus -->|scrapes| SlowPath
    Grafana --> Prometheus
```

`/v1/predict` and `/v1/generate` share the same auth/rate-limit filter
chain and the same `WorkerCallPipeline` (admission control → fair queue →
retry → circuit breaker), but only `/v1/predict` consults the response
cache — a token stream isn't cacheable the same way a batch classification
result is, and only classification traffic gets mirrored to a shadow
candidate. Full per-decision rationale in [docs/PLAN.md](docs/PLAN.md).

## Highlights

Each of these is backed by a real, reproducible measurement — not an
estimate — linked in [Benchmarks](#benchmarks) below.

- **Dynamic batching with a measured, non-obvious knee.** An
  unaccumulated batcher (`max_wait_ms=0`) is *worse* than no batcher at
  all (672.6 → 342.5 req/s) — it serializes inference without buying any
  coalescing. Tuned correctly (`max_wait_ms=1`), it *beats* the unbatched
  baseline on both throughput and latency simultaneously (694.1 req/s,
  27.31ms p50 vs. 672.6 req/s, 28.25ms unbatched).
- **Atomic rate limiting**, not check-then-write: a Redis Lua script makes
  the token-bucket check and decrement one atomic operation, verified
  under real concurrent burst load rather than assumed correct.
- **Admission control + fair queueing**: Little's-Law-derived admission
  shedding (verified emitting real `429`s under a burst) and Deficit
  Round Robin fair queueing across tenants per worker pool — plain
  weighted round robin lets one tenant monopolize a scarce pool in
  consecutive bursts; DRR doesn't.
- **Resilience**: a circuit breaker captured live cycling
  CLOSED → OPEN → CLOSED against a killed and recovered worker, deadline
  propagation from gateway to worker, jittered retries, and graceful
  degradation (a canned response, not an error, while a breaker is open).
- **A/B and shadow routing**: deterministic weighted routing (a stable
  hash keeps a tenant on the same model version across requests) and
  fire-and-forget shadow-candidate mirroring for offline comparison,
  isolated so a shadow-path failure can never affect the primary
  response.
- **Full observability**: Prometheus metrics from the gateway and both
  workers, a provisioned Grafana dashboard, and a React admin console for
  tenants, API keys, model versions, and per-tenant usage.
- **Real ML, not a stub**: a from-scratch MiniLM fine-tune on CLINC150
  (150 intents across 10 domains, plus out-of-scope detection), quantized
  to ONNX int8, reaching 87.95% accuracy after diagnosing and fixing an
  undertrained first pass (54.3% → 88.5% by identifying the loss curve
  hadn't plateaued yet, not by guessing).
- **Deployed for real**, not just `docker compose up` on a laptop — three
  services live on free-tier infrastructure with no credit card, wired to
  a managed Postgres and Redis, with a production Spring profile that
  fails loudly on missing config instead of silently falling back to
  dev defaults.

## Benchmarks

Headline numbers from every load-test writeup, in one place (methodology
and full data in each linked file):

| Config | Throughput | p50 |
|---|---|---|
| Fast-path worker only, unbatched, 20 VUs ([week1](load-test/results/week1-baseline.md)) | 672.6 req/s | 28.25 ms |
| + gateway (auth/routing/metering), unbatched, 20 VUs ([week3](load-test/results/week3-gateway.md)) | 490.8 req/s | 39.19 ms |
| + gateway, response cache warm (99.7% hit rate, repeating queries) ([week3](load-test/results/week3-gateway.md)) | — | 19.19 ms *(cache hit avg)* |
| + dynamic batcher, `max_wait_ms=1`, 20 VUs ([week4](load-test/results/week4-sweep.md)) | **694.1 req/s** | **27.31 ms** |
| + dynamic batcher, `max_wait_ms=1`, 100 VUs ([week4](load-test/results/week4-sweep.md)) | **965.4 req/s** | 94.75 ms |

The batcher row is the one to read carefully: at matching concurrency
(20 VUs) it beats the *unbatched raw worker* baseline on both throughput
and latency simultaneously — batching more than pays for the gateway's own
overhead once `max_wait_ms` is tuned into the safe zone (see
[week4-sweep.md](load-test/results/week4-sweep.md) for the full sweep and
the "knee" past which more waiting makes both metrics worse at once).
The slow path has no throughput number in the same sense — llama.cpp here
serves one generation at a time by design — its evidence is the resilience
mechanisms themselves, in
[week5-chaos.md](load-test/results/week5-chaos.md).

## Tech stack

| Layer | Choice |
|---|---|
| Gateway | Java 17, Spring Boot 3.3 (WebFlux, reactive end to end), R2DBC, Resilience4j, Micrometer |
| Fast-path worker | Python, FastAPI, ONNX Runtime (int8 dynamic quantization), a hand-rolled asyncio batcher |
| Slow-path worker | Python, FastAPI, llama-cpp-python (GGUF, Q4_K_M) |
| Model | MiniLM (fast-path, fine-tuned on CLINC150), Qwen2.5-0.5B-Instruct (slow-path) |
| Data | Postgres (R2DBC, reactive), Redis (rate limiting, caching) |
| Admin UI | React 19, TypeScript, Vite |
| Observability | Prometheus, Grafana (provisioned dashboards) |
| Deployment | Render (all three backend services), Supabase (Postgres), Upstash (Redis) — free tier, no credit card |
| CI | GitHub Actions — Java/Maven, two independent pytest suites, Vitest + TypeScript build |

## Repository layout

```
gateway/            Spring Boot WebFlux gateway
workers/fast-path/  Fine-tuned CLINC150 intent classifier -- 150 intents
                     across 10 domains + out-of-scope detection (ONNX int8)
workers/slow-path/  Qwen2.5-0.5B-Instruct served via llama-cpp-python
admin-ui/           React admin console -- tenants, keys, model versions, usage
infra/               docker-compose, Postgres init scripts, Prometheus + Grafana config
load-test/k6/       k6 load test scripts
docs/               Design doc and build order
```

## Running locally

Needs Docker Desktop, Java 17 + Maven, Python 3.11+, and Node 20+.

```bash
# 1. Postgres + Redis (schema and two demo tenants/API keys auto-seed)
cd infra
docker compose up -d postgres redis

# 2. fast-path worker (a pretrained model is already committed under
#    workers/fast-path/models/ -- no training required to run this)
cd ../workers/fast-path
python -m venv .venv && .venv/Scripts/activate   # .venv/bin/activate on macOS/Linux
pip install -r requirements.txt
uvicorn app.main:app --port 8001

# 3. slow-path worker (downloads the GGUF once, ~470MB)
cd ../slow-path
python -m venv .venv && .venv/Scripts/activate
pip install -r requirements.txt
python -c "
from huggingface_hub import hf_hub_download
hf_hub_download(
    repo_id='Qwen/Qwen2.5-0.5B-Instruct-GGUF',
    filename='qwen2.5-0.5b-instruct-q4_k_m.gguf',
    local_dir='models',
)"
uvicorn app.main:app --port 8002

# 4. Gateway
cd ../../gateway
mvn spring-boot:run
curl http://localhost:8090/status

# 5. Optional -- Prometheus + Grafana
cd ../infra && docker compose up -d prometheus grafana   # Grafana: http://localhost:3000

# 6. Optional -- Admin UI
cd ../admin-ui && npm install && npm run dev -- --port 5174
```

Or everything as containers, no host processes at all:

```bash
cd infra
docker compose up --build
```

Two dev-only demo API keys are seeded automatically:
`gw_demo_5f8a...` (pro tier, effectively unthrottled) and `gw_free_9c2a...`
(free tier, 60 rpm — for exercising the rate limiter). Full quickstart
detail, including retraining the fast-path model from scratch and
reproducing the load-test sweeps, is in [docs/PLAN.md](docs/PLAN.md).

## Known limitations

- `/v1/generate`'s SSE response can be missing its final chunk terminator
  under strict HTTP/1.1 clients (Python `requests`, k6) when an R2DBC
  call runs earlier in the same request — root-caused as a Reactor
  Netty / R2DBC driver interaction at this stack version, not yet fixed.
  `curl` and browser `EventSource` are unaffected.
- Free-tier hosting means cold starts (~50s) after ~15 minutes of
  inactivity on any of the three services.
- The seeded demo API key is intentionally public (it's in a committed
  SQL file) — fine for trying the live demo, not meant for anything
  beyond that.

## Further reading

[docs/PLAN.md](docs/PLAN.md) has the full week-by-week design rationale,
every architectural decision, and the complete build order this project
followed.
