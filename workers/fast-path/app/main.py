import os
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Response
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Gauge, Histogram, generate_latest

from app.batcher import DynamicBatcher
from app.model import IntentClassifier
from app.schemas import (
    BatchConfigRequest,
    BatchStatsResponse,
    ClassifyRequest,
    ClassifyResponse,
)

MODEL_DIR = os.environ.get("MODEL_DIR", "models/clinc150-minilm-onnx-int8")
DEFAULT_MAX_BATCH = int(os.environ.get("BATCH_MAX_SIZE", "16"))
DEFAULT_MAX_WAIT_MS = float(os.environ.get("BATCH_MAX_WAIT_MS", "10"))

_state: dict[str, object] = {}

# Week 6: Prometheus metrics. Batch size and queue depth are the two
# numbers the Week 4 sweep (load-test/results/week4-sweep.md) showed
# actually matter for this worker's throughput/latency tradeoff, so
# they're first-class here rather than inferred from request counts.
REQUEST_LATENCY = Histogram(
    "fastpath_classify_latency_seconds",
    "ONNX forward-pass latency for the batch this request landed in (excludes time queued waiting for the batch to form)",
    buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5),
)
BATCH_SIZE = Histogram(
    "fastpath_batch_size",
    "Number of items in each ONNX forward pass",
    buckets=(1, 2, 4, 8, 16, 32, 64, 128),
)
REQUESTS_TOTAL = Counter("fastpath_requests_total", "Total /v1/classify requests")
QUEUE_DEPTH = Gauge("fastpath_queue_depth", "Items currently waiting in the batcher queue")


@asynccontextmanager
async def lifespan(app: FastAPI):
    classifier = IntentClassifier(MODEL_DIR)
    batcher = DynamicBatcher(
        classify_fn=classifier.classify,
        max_batch=DEFAULT_MAX_BATCH,
        max_wait_ms=DEFAULT_MAX_WAIT_MS,
    )
    await batcher.start()
    _state["classifier"] = classifier
    _state["batcher"] = batcher
    QUEUE_DEPTH.set_function(batcher.queue_depth)
    yield
    await batcher.stop()
    _state.clear()


app = FastAPI(title="fast-path intent classifier", lifespan=lifespan)


@app.get("/healthz")
def healthz():
    ok = "classifier" in _state
    return {"status": "ok" if ok else "loading"}


@app.get("/metrics")
def metrics():
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)


@app.post("/v1/classify", response_model=ClassifyResponse)
async def classify(req: ClassifyRequest):
    classifier: IntentClassifier | None = _state.get("classifier")
    batcher: DynamicBatcher | None = _state.get("batcher")
    if classifier is None or batcher is None:
        raise HTTPException(status_code=503, detail="model not loaded yet")
    results, latency_ms, batch_size = await batcher.submit(req.texts)
    REQUESTS_TOTAL.inc()
    REQUEST_LATENCY.observe(latency_ms / 1000.0)
    BATCH_SIZE.observe(batch_size)
    return ClassifyResponse(
        results=results,
        model_version=classifier.model_version,
        latency_ms=latency_ms,
    )


@app.post("/admin/batch-config", response_model=BatchStatsResponse)
def set_batch_config(config: BatchConfigRequest):
    """Reconfigures the running batcher without a restart -- used by the
    Week 4 sweep (load-test/sweep.py) to try many (max_batch, max_wait_ms)
    combinations against one live process. Not authenticated: the worker
    is only ever reached through the gateway or from localhost tooling in
    this project, never exposed directly."""
    batcher: DynamicBatcher | None = _state.get("batcher")
    if batcher is None:
        raise HTTPException(status_code=503, detail="batcher not started yet")
    batcher.configure(config.max_batch, config.max_wait_ms)
    return _stats_response(batcher)


@app.get("/admin/batch-stats", response_model=BatchStatsResponse)
def get_batch_stats():
    batcher: DynamicBatcher | None = _state.get("batcher")
    if batcher is None:
        raise HTTPException(status_code=503, detail="batcher not started yet")
    return _stats_response(batcher)


def _stats_response(batcher: DynamicBatcher) -> BatchStatsResponse:
    return BatchStatsResponse(
        max_batch=batcher.max_batch,
        max_wait_ms=batcher.max_wait_ms,
        total_batches=batcher.stats.total_batches,
        total_items=batcher.stats.total_items,
        avg_batch_size=batcher.stats.avg_batch_size,
    )
