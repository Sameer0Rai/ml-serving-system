# ML serving gateway

A multi-tenant model-serving gateway (Spring Boot WebFlux) fronting two
models with opposite performance profiles — a fine-tuned classifier and a
tiny local LLM — with the production concerns a real serving platform
needs: auth, rate limiting, admission control, fair queueing, caching,
routing/versioning, resilience, metering, and dynamic batching.

Full design, rationale, and build order: [docs/PLAN.md](docs/PLAN.md).

## Resuming work in a new session

Nothing runs persistently between sessions — Docker Desktop, Postgres,
Redis, the fast-path worker, and the gateway are all separate processes
that die when the machine/session restarts. All the *data* that matters
survives on disk though (trained checkpoints, ONNX exports, the venv,
every doc and result file) — only the running processes need bringing
back up, in this order:

```bash
# 1. Docker Desktop (Postgres + Redis run in it) -- start it from the Start
#    Menu, or: "C:\Users\samee\AppData\Local\Programs\DockerDesktop\Docker Desktop.exe"
#    Wait for `docker info` to succeed before continuing.

# 2. Postgres + Redis
cd infra
docker compose up -d postgres redis
# On an older volume, apply newer migrations by hand once:
#   docker exec -i infra-postgres-1 psql -U gateway -d gateway < postgres/002_slow_path.sql
#   docker exec -i infra-postgres-1 psql -U gateway -d gateway < postgres/003_clinc150.sql

# 3. Fast-path worker (model artifacts are already on disk -- no need to
#    re-run train.py/export_onnx.py unless you want to retrain)
cd ../workers/fast-path
.venv/Scripts/activate
uvicorn app.main:app --port 8001
# batcher config resets to BATCH_MAX_SIZE=16 / BATCH_MAX_WAIT_MS=10 on every restart

# 4. Slow-path worker (GGUF model from Week 5 is already on disk)
cd ../slow-path
.venv/Scripts/activate
uvicorn app.main:app --port 8002

# 5. Gateway
cd ../../gateway
mvn spring-boot:run

# 6. Sanity check
curl http://localhost:8001/healthz
curl http://localhost:8002/healthz
curl http://localhost:8090/status

# 7. Optional: Prometheus + Grafana (Week 6 observability)
cd ../infra
docker compose up -d prometheus grafana
# Grafana: http://localhost:3000 (admin/admin, or browse anonymously)
# Prometheus: http://localhost:9090

# 8. Optional: admin UI (Week 6)
cd ../admin-ui
npm install   # first time only
npm run dev -- --port 5174   # 5174, not Vite's default 5173 -- see choices.md
```

Demo API keys (`gw_demo_...` pro tier, `gw_free_...` free tier), the
`clinc150-intent-v1` model registry row (as of `003_clinc150.sql` --
retired the original `banking77-intent-v1` row when fast-path swapped
models, see choices.md), and the `qwen2.5-0.5b-instruct-v1` row are all
seeded automatically by `infra/postgres/` the first time Postgres starts
against a fresh volume — nothing to redo unless the volume gets removed
(`docker compose down -v`).

## Layout

```
gateway/            Spring Boot WebFlux gateway (Week 2+)
workers/fast-path/  Fine-tuned CLINC150 intent classifier -- 150 intents
                    across 10 domains + out-of-scope detection (ONNX int8)
workers/slow-path/  Qwen2.5-0.5B-Instruct served via llama-cpp-python (Week 5)
admin-ui/           React admin console -- tenants, keys, model versions, usage (Week 6)
infra/               docker-compose, Postgres init scripts, Prometheus + Grafana config
load-test/k6/       k6 load test scripts
docs/               Design doc and build order
```

## Architecture

```
                                    ┌──────────────────────────────────────┐
                                    │              Gateway (WebFlux)         │
   client ── POST /v1/predict ────▶│  ApiKeyAuthFilter → RateLimitFilter →  │
              or /v1/generate      │  ModelResolver → PredictCacheService   │──▶ fast-path (ONNX, batched)
                                    │  (predict only) → WorkerCallPipeline:  │
                                    │  AdmissionControl → FairQueueGate →    │──▶ slow-path (llama.cpp, SSE)
                                    │  Retry → CircuitBreaker → worker call  │
                                    └──────────────────────────────────────┘
                                       │            │             │
                                    Postgres       Redis      Prometheus
                                 (tenants, keys,  (rate      (metrics, scraped
                                  model_versions,  limit,     by Grafana)
                                  request_logs)    cache,
                                                   API-key
                                                   cache)
```

`/v1/predict` and `/v1/generate` share the same auth/rate-limit filter
chain and the same `WorkerCallPipeline` (admission control → fair queue →
retry → circuit breaker), but only `/v1/predict` consults the response
cache — a stream of tokens isn't cacheable the same way a batch
classification result is. See [docs/PLAN.md](docs/PLAN.md) for the full
per-week design rationale and [choices.md](choices.md) for every
implementation decision (gitignored, private).

## Status

Week 1 done: the fast-path worker's train → export → quantize → serve
pipeline runs end to end and is load-tested (672.6 req/s, p50 28ms, p95
43ms — see [load-test/results/week1-baseline.md](load-test/results/week1-baseline.md)).
It's currently serving a **stub checkpoint** (untrained classification head
on the pretrained MiniLM encoder — latency/throughput numbers are real,
predictions are garbage until a real fine-tune runs on Colab).

Week 2 done: the gateway now does real auth, routing, and metering against
Postgres — `POST /v1/predict` authenticates via API key, resolves the
model through the registry, proxies to the fast-path worker, and logs the
request asynchronously. Verified end-to-end (see
[docs/PLAN.md](docs/PLAN.md#status)).

Week 3 done: Redis-backed token-bucket rate limiting (atomic via a Lua
script, verified under real burst concurrency) and a response cache
(99.7% hit rate on a repeating-query load, hits ~2.6x faster than misses).
Re-measured against Week 1's raw-worker baseline — gateway overhead is
~27% lower throughput and ~11-12ms added at p50/p90/p95, entirely
attributable to the added Postgres/Redis round trips. See
[load-test/results/week3-gateway.md](load-test/results/week3-gateway.md).

Week 4 done: the dynamic batcher, and the sweep that finds its knee. A
batcher with no accumulation window (`max_wait_ms=0`) is *worse* than no
batcher at all (trades away FastAPI's thread-pool concurrency for nothing);
just 1ms already flips that (20 VUs: 694 req/s, beating the Week 1
baseline, at matching latency); past the point where a batch already
contains everything currently in flight, more waiting makes both
throughput and latency worse at once. Full writeup:
[load-test/results/week4-sweep.md](load-test/results/week4-sweep.md).

Week 5 done: the slow path is live — a llama-cpp-python-served
Qwen2.5-0.5B-Instruct behind `POST /v1/generate` (SSE), plus the resilience
layer that only matters once two pools with very different SLOs share a
gateway: admission control (Little's-Law-derived, verified shedding real
`429`s under a burst), fair queueing (Deficit Round Robin across tenants
per worker pool — see [choices.md](choices.md) for why plain weighted
round robin isn't enough), a Resilience4j circuit breaker (captured live
going CLOSED → OPEN on a killed worker and back to CLOSED on recovery),
deadline propagation, jittered retries, and graceful degradation (a canned
response instead of an error while the breaker is open). Full chaos-test
writeup: [load-test/results/week5-chaos.md](load-test/results/week5-chaos.md).
**Known issue**: the gateway's SSE response is missing its final chunk
terminator under this stack when an R2DBC call runs earlier in the same
request — real clients (`curl`, browser `EventSource`) are unaffected, but
strict clients (Python `requests`, k6) reject it; root-caused but not yet
fixed, see choices.md.

Week 6 (observability + admin UI) done: Prometheus scrapes the gateway
(`/actuator/prometheus` — request counts, rate-limit rejections, cache hit
rate, circuit breaker state, HTTP latency histograms) and both workers
(`/metrics` — batch size, queue depth, generation latency), with a
provisioned Grafana dashboard (8 panels) covering all of it. A small React
admin console (`admin-ui/`) manages tenants, API keys, model versions, and
usage — its own `/api/admin/**` backend, gated by a separate HTTP Basic
admin credential (not a tenant API key). Verified live end-to-end,
including a real CORS-preflight bug found and fixed along the way — see
choices.md. **Not done**: Oracle Cloud deployment needs an Oracle account
and manual provisioning that can't happen from an assistant session (see
docs/PLAN.md); everything above has been verified locally only.

## Benchmark summary

Headline numbers from every load-test writeup, in one place (methodology
and full data in each linked file — none of this is estimated):

| Config | Throughput | p50 |
|---|---|---|
| Fast-path worker only, unbatched, 20 VUs ([week1](load-test/results/week1-baseline.md)) | 672.6 req/s | 28.25 ms |
| + gateway (auth/routing/metering), unbatched, 20 VUs ([week3](load-test/results/week3-gateway.md)) | 490.8 req/s | 39.19 ms |
| + gateway, response cache warm (99.7% hit rate, repeating queries) ([week3](load-test/results/week3-gateway.md)) | — | 19.19 ms *(cache hit avg)* |
| + dynamic batcher, `max_wait_ms=1`, 20 VUs ([week4](load-test/results/week4-sweep.md)) | **694.1 req/s** | **27.31 ms** |
| + dynamic batcher, `max_wait_ms=1`, 100 VUs ([week4](load-test/results/week4-sweep.md)) | **965.4 req/s** | 94.75 ms |

The Week 4 batcher row is the one to read carefully: at matching
concurrency (20 VUs) it beats the *unbatched raw worker* baseline on both
throughput and latency simultaneously — batching more than pays for the
gateway's own overhead once `max_wait_ms` is tuned into the safe zone (see
week4-sweep.md for the full sweep and the "knee" past which more waiting
makes both metrics worse at once). Week 5's slow path has no throughput
number in the same sense — llama.cpp here serves one generation at a time
by design (see choices.md) — its evidence is the resilience mechanisms
themselves (circuit breaker cycle, admission shedding, deadline
enforcement), in [week5-chaos.md](load-test/results/week5-chaos.md).

## Fast-path worker: quickstart

```bash
cd workers/fast-path
python -m venv .venv
.venv/Scripts/activate        # .venv/bin/activate on macOS/Linux
# requirements.txt is serving-only (what the Docker image installs) --
# training/exporting needs the extras in requirements-train.txt too (torch,
# accelerate, datasets, evaluate, scikit-learn, optimum). See that file's
# comment and choices.md for why they're split.
pip install -r requirements-train.txt

# Stub run: skips training, just saves an untrained checkpoint so the rest
# of the pipeline can be built and tested today.
python train.py --dataset clinc150 --stub --output-dir checkpoints/clinc150-minilm

# Real fine-tune -- CPU works fine, no GPU/Colab required (~90 min on a
# 10-core laptop CPU for 16 epochs; see choices.md for the measured
# timings and why 16 epochs + warmup, not the plan's original 4):
#   python train.py --dataset clinc150 --epochs 16 --warmup-ratio 0.1 \
#       --output-dir checkpoints/clinc150-minilm
# (--dataset banking77 also still works, single-domain, no out-of-scope
# class -- the original Week 1 dataset, kept as an option in train.py.)

python export_onnx.py \
  --checkpoint-dir checkpoints/clinc150-minilm \
  --output-dir models/clinc150-minilm-onnx-int8

uvicorn app.main:app --port 8001
```

(Serving alone -- no training/exporting -- only needs `pip install -r
requirements.txt`, without the `-train` extras above.)

Then:

```bash
curl -X POST http://localhost:8001/v1/classify \
  -H "Content-Type: application/json" \
  -d '{"texts": ["I lost my card, what do I do?"]}'
```

Baseline load test (this is the pre-batching, one-request-one-forward-pass
number; see below for the batcher):

```bash
k6 run --vus 20 --duration 30s load-test/k6/baseline.js
```

Every request now goes through the dynamic batcher (`app/batcher.py`),
tunable without restarting the process:

```bash
curl -X POST http://localhost:8001/admin/batch-config \
  -H "Content-Type: application/json" \
  -d '{"max_batch": 32, "max_wait_ms": 10}'

curl http://localhost:8001/admin/batch-stats
```

Defaults (`BATCH_MAX_SIZE=16`, `BATCH_MAX_WAIT_MS=10` env vars) sit inside
the range the sweep found safe. To reproduce the full sweep and regenerate
`load-test/results/week4-sweep.md`'s numbers:

```bash
python load-test/sweep.py                                    # 100 VUs, 3 batch ceilings x 8 wait values
SWEEP_VUS=20 SWEEP_MAX_BATCH_VALUES=32 SWEEP_OUT_DIR=load-test/results/week4-sweep-20vu python load-test/sweep.py
```

## Slow-path worker: quickstart

```bash
cd workers/slow-path
python -m venv .venv
.venv/Scripts/activate        # .venv/bin/activate on macOS/Linux
pip install -r requirements.txt   # needs the prebuilt-wheel extra index in
                                   # requirements.txt -- see choices.md if
                                   # `pip install llama-cpp-python` fails on Windows

python -c "
from huggingface_hub import hf_hub_download
hf_hub_download(
    repo_id='Qwen/Qwen2.5-0.5B-Instruct-GGUF',
    filename='qwen2.5-0.5b-instruct-q4_k_m.gguf',
    local_dir='models',
)"

uvicorn app.main:app --port 8002
```

Then:

```bash
curl -N -X POST http://localhost:8002/v1/generate \
  -H "Content-Type: application/json" \
  -d '{"prompt": "Say hello in exactly three words.", "max_tokens": 20}'
```

Streams `data: {"token": "...", "index": n}` events, ending with
`data: {"done": true, "model_version": ..., "latency_ms": ..., "tokens_generated": ...}`.

## Gateway: quickstart

Needs Postgres + Redis up (schema and two demo tenants/API keys auto-seed
on first start) and the fast-path and slow-path workers running (see
above).

```bash
cd infra
docker compose up -d postgres redis   # postgres on host port 5433 -- see docker-compose.yml

cd ../gateway
mvn spring-boot:run
curl http://localhost:8090/status   # 8090, not 8080 -- see choices.md
```

Then, with the fast-path worker running on `:8001`:

```bash
curl -X POST http://localhost:8090/v1/predict \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401" \
  -d '{"model": "clinc150-intent", "texts": ["I lost my card, what do I do?"]}'
```

`model` can be a bare family name (routes to whichever version is marked
default in Postgres) or an exact `alias` to pin a specific version. The
response includes `cache_hit`; repeating the same request returns the
cached result without calling the worker.

And, with the slow-path worker running on `:8002`:

```bash
curl -N -X POST http://localhost:8090/v1/generate \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401" \
  -d '{"model": "qwen2.5-0.5b-instruct", "prompt": "Say hello in exactly three words.", "max_tokens": 20}'
```

Always returns HTTP 200 (including for admission rejection, a saturated
circuit breaker, or an exceeded deadline) with the outcome reported inside
the SSE stream (`{"error": "..."}` or `{"degraded": true, ...}`) — see
choices.md for why.

Two dev-only demo API keys are seeded by
[infra/postgres/001_schema.sql](infra/postgres/001_schema.sql):
`gw_demo_5f8a...` on the `pro` tier (120,000 rpm — effectively unthrottled)
and `gw_free_9c2a...` on the `free` tier (60 rpm) for exercising the rate
limiter. Requests past a tier's limit get `429` with a `Retry-After`
header. API key lookups are cached in Redis for 30s
(`gateway/.../auth/ApiKeyCache.java`) after the first hit.

Re-measure against the gateway (compare with the Week 1 worker-only
baseline above):

```bash
k6 run --vus 20 --duration 30s load-test/k6/gateway.js
k6 run --vus 5 --duration 20s load-test/k6/generate.js   # see the known-issue note in the script
```

## Observability: quickstart

```bash
cd infra
docker compose up -d prometheus grafana
```

Prometheus (`http://localhost:9090`) scrapes `host.docker.internal:{8090,8001,8002}` —
the gateway and both workers, run on the host per the flow above (see
`infra/prometheus/prometheus.yml`). Grafana (`http://localhost:3000`,
`admin`/`admin`, or browse without logging in — anonymous Viewer access
is enabled for local/demo use) auto-loads the "ML Gateway" dashboard from
`infra/grafana/dashboards/ml-gateway.json`: request rate, gateway latency
percentiles, fast-path batch size/queue depth/latency, slow-path
generation latency, cache hit rate, rate-limit rejections, and circuit
breaker state.

## Admin UI: quickstart

```bash
cd admin-ui
npm install
npm run dev -- --port 5174
```

Open `http://localhost:5174`, sign in with the admin credential
(`admin`/`admin` by default — `gateway.admin.username`/`password` in
`application.yml`). Manages tenants, API keys (plaintext shown once, at
creation), model versions (including swapping which version is the
family's default), and a per-tenant usage summary. Talks to the gateway's
`/api/admin/**` API (CORS-enabled for `http://localhost:*`, separate from
the tenant-facing `/v1/**` API and its API-key auth).

## Everything together

```bash
cd infra
docker compose up --build
```

Builds and runs all seven services (postgres, redis, fast-path, slow-path,
gateway, prometheus, grafana) purely as containers, container-to-container
— no host processes involved. The gateway activates a `docker` Spring
profile (`application-docker.yml`, set via `SPRING_PROFILES_ACTIVE` in
`infra/docker-compose.yml`) that points it at `postgres`/`redis`/
`fast-path`/`slow-path` by service name instead of `localhost`. Verified
live: `/v1/predict`, `/v1/generate` (real SSE), and `/api/admin/tenants`
all returned correct responses end-to-end through the fully containerized
stack — this is what an Oracle Cloud deployment will actually run (see
docs/PLAN.md's Week 6 status). The slow-path container still needs its
GGUF model downloaded to `workers/slow-path/models/` on the host first
(see the Slow-path worker quickstart above) since it's bind-mounted, not
baked into the image.

Note: this fully-containerized mode and the host-run dev workflow
described above both publish the same host ports (8090/8001/8002/etc.),
so don't run both at once — stop the host-run `mvn`/`uvicorn` processes
before `docker compose up --build`, or vice versa.

## Free-tier deployment (no credit card)

docs/PLAN.md's primary deployment target is one self-operated Oracle Cloud
VM — but Oracle's Always Free signup requires a credit card for identity
verification, a real blocker if you don't have one. The plan's own
documented fallback covers exactly this: split across managed free tiers,
none of which ask for a card. Trade-off, same as the plan says: *"every
free tier has exactly one catch: it sleeps, it meters, or you operate
it."* Render sleeps free web services after ~15 minutes idle and
cold-starts on the next request — fine for a "here's a live demo, here's a
key" link, not where you'd measure real numbers (those already exist,
measured locally, in `load-test/results/`).

**Correction from an earlier version of this section**: Hugging Face
Spaces was originally planned for the two workers, but HF now requires a
paid PRO subscription for Docker-SDK Spaces — only the Static SDK (no
backend process at all) is free, which can't run a FastAPI service. Found
this out only when actually trying to create the Space, not in advance —
see choices.md. All three backend pieces (gateway, fast-path, slow-path)
now deploy to Render instead, as three separate free Web Services in the
same account, each pointed at a different Dockerfile in this one repo.

| Piece | Service | Sign up |
|---|---|---|
| Postgres | [Neon](https://neon.tech) or [Supabase](https://supabase.com) | No card |
| Redis | [Upstash](https://upstash.com) | No card |
| Gateway | [Render](https://render.com) | No card |
| fast-path worker | Render (a second Web Service) | No card |
| slow-path worker | Render (a third Web Service) | No card |

**Known risk, not yet resolved**: Render's free Web Services have limited
RAM (historically around 512MB — check the current number on Render's
pricing page when you sign up, the same lesson HF just taught). fast-path's
23MB ONNX model should fit easily; slow-path's ~470MB GGUF plus
llama.cpp's runtime overhead might not. Won't know for certain until it's
actually deployed and tested.

### 1. Postgres (Neon or Supabase)

Create a project, then apply the schema — `infra/postgres/001_schema.sql`
through `004_ab_shadow.sql`, **in that numeric order** (later files
`ALTER`/reference tables the earlier ones create). Either:

- Paste each file's contents into the dashboard's web SQL editor, one at a
  time, in order; or
- `psql "<connection string from the dashboard>" -f infra/postgres/001_schema.sql`,
  repeated for each file.

Both Neon and Supabase are vanilla managed Postgres — nothing in these
files is Docker- or `docker-entrypoint-initdb.d`-specific, they're just
SQL. From the connection string/dashboard, note down the **host, port,
database name, username, and password** separately — the gateway's prod
config (below) wants them as separate values, not one URL.

### 2. Redis (Upstash)

Create a database, region close to wherever Render ends up. Copy the
**`rediss://` connection string** shown in the dashboard (the extra `s` —
TLS — matters; Spring Boot's Redis auto-configuration turns TLS on based
on that URL scheme alone).

### 3. All three backend services (Render)

Push this repo to GitHub first if you haven't (also what makes
`.github/workflows/ci.yml` start actually running). Then, for each of the
three services below: Render dashboard → New → Web Service → connect the
same GitHub repo → set **Root Directory** as listed (Render auto-detects
the `Dockerfile` in that directory — no separate Dockerfile Path field
needed or reliably available) → Instance Type = Free.

| Service | Root Directory | Env vars |
|---|---|---|
| fast-path | `workers/fast-path` | none required |
| slow-path | `workers/slow-path` | none required |
| gateway | `gateway` | see below |

For local dev / an Oracle-style VM instead, `infra/docker-compose.yml`
explicitly builds `workers/slow-path/Dockerfile.local` (bind-mounts the
model) rather than the default `Dockerfile` (bakes it in via a build-time
download) — see that file's comment and choices.md for why there are two.

Deploy fast-path and slow-path first and note the `https://<service>.onrender.com`
URL Render gives each one — the gateway needs both.

Gateway's environment variables (Render dashboard, not committed
anywhere):

| Variable | Value |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | from step 1 |
| `REDIS_URL` | the `rediss://...` string from step 2 |
| `FAST_PATH_URL`, `SLOW_PATH_URL` | the two Render service URLs above |
| `ADMIN_USERNAME`, `ADMIN_PASSWORD` | pick your own — this gates `/api/admin/**`, never leave it as `admin`/`admin` on a public deployment |

These all map onto `gateway/src/main/resources/application-prod.yml`,
which only activates under the `prod` profile and (deliberately) has no
fallback defaults — a missing variable fails loudly at startup rather than
silently reusing a local-dev value. Render sets `PORT` itself for all
three services; the gateway respects it via `server.port: ${PORT:8090}`
in that same file, and both workers' Dockerfiles now do
`--port ${PORT:-8001}` / `${PORT:-8002}` (shell-form `CMD`, changed
specifically for this — see choices.md) instead of a hardcoded port.

Once it's live, `https://<your-gateway-service>.onrender.com/status`
should respond, and the same `/v1/predict` / `/api/admin/tenants` curl
examples above work against that URL with `gw_demo_...` swapped for a real
key you mint via the admin API (the seeded demo keys only exist if you ran
the seed `INSERT`s in step 1 — fine for a personal demo, but mint a fresh
key if this is ever shared beyond you).

### 4. Metrics (optional, not yet wired)

Grafana Cloud's free tier was the fifth piece in the original fallback
plan, but wiring it up is different work from the rest — Grafana Cloud is
push-based (`remote_write`) rather than the pull-based scrape
`infra/prometheus/prometheus.yml` currently does, so it needs its own
agent/config, not just an env var. Not built yet; the gateway and both
workers still expose `/actuator/prometheus` and `/metrics` directly if you
want to point something at them in the meantime.
