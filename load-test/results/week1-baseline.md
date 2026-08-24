# Week 1 baseline: fast-path worker, no batching

## Methodology

- Target: `workers/fast-path` FastAPI worker only — no gateway in front, no
  batching engine (that's Week 4). One `uvicorn` process, default single
  worker, `IntentClassifier.classify()` runs one ONNX Runtime forward pass
  per HTTP request.
- Model: `banking77-minilm-onnx-int8` — **stub checkpoint** (pretrained
  MiniLM encoder, untrained/randomly-initialized classification head).
  Latency and throughput numbers are valid; prediction quality is not (see
  docs/PLAN.md status — real fine-tune pending on Colab GPU).
- Load: k6, `--vus 20 --duration 30s`, one text per request, request bodies
  drawn from a fixed pool of 8 sample Banking77-style queries
  (`load-test/k6/baseline.js`).
- Machine: local dev machine (not the eventual Oracle deploy target) — a
  pinned re-run against the actual deploy environment should happen before
  quoting these numbers externally.

## Results

| Metric | Value |
|---|---|
| Throughput | 672.6 req/s |
| p50 (median) | 28.25 ms |
| p90 | 39.25 ms |
| p95 | 43.27 ms |
| max | 160.75 ms |
| Error rate | 0.00% (20,194 / 20,194 succeeded) |

## Why this baseline matters

This is the "before" side of the Week 4 story: right now every request gets
its own ONNX Runtime forward pass, no matter how many other requests are
in flight at the same instant. The dynamic batcher's whole pitch is that a
batch of N costs nowhere near N times a batch of 1 on this model — so
throughput should climb substantially past 672.6 req/s once concurrent
requests get coalesced into shared forward passes, at the cost of some added
per-request latency from the accumulation window. That tradeoff curve
(`MAX_WAIT_MS` x `MAX_BATCH` -> throughput/p95) is what Week 4 produces.
