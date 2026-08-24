import json
import os
import time
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, Response
from fastapi.responses import StreamingResponse
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Gauge, Histogram, generate_latest

from app.model import LlamaGenerator
from app.schemas import GenerateDoneEvent, GenerateRequest, TokenChunk
from app.streamer import TokenStreamer

MODEL_PATH = os.environ.get("MODEL_PATH", "models/qwen2.5-0.5b-instruct-q4_k_m.gguf")
N_CTX = int(os.environ.get("LLAMA_N_CTX", "2048"))
N_THREADS = int(os.environ.get("LLAMA_N_THREADS", "2"))

_state: dict[str, object] = {}

# Week 6: Prometheus metrics. No batch-size metric here (unlike fast-path)
# -- slow-path has no cross-request batching, see app/streamer.py -- so
# in-flight generations (0 or 1, per the fair-queue concurrency cap the
# gateway enforces for this pool) is the analogous "how busy is this
# worker right now" signal.
REQUESTS_TOTAL = Counter("slowpath_requests_total", "Total /v1/generate requests")
GENERATION_LATENCY = Histogram(
    "slowpath_generation_latency_seconds",
    "Full generation latency, first token requested to last token produced",
    buckets=(0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 20.0),
)
TOKENS_GENERATED = Histogram(
    "slowpath_tokens_generated",
    "Tokens produced per request",
    buckets=(1, 5, 10, 25, 50, 100, 250),
)
IN_FLIGHT = Gauge("slowpath_in_flight", "Generations currently in progress")


@asynccontextmanager
async def lifespan(app: FastAPI):
    generator = LlamaGenerator(MODEL_PATH, n_ctx=N_CTX, n_threads=N_THREADS)
    _state["generator"] = generator
    _state["streamer"] = TokenStreamer(generator.generate_stream)
    yield
    _state.clear()


app = FastAPI(title="slow-path LLM worker", lifespan=lifespan)


@app.get("/healthz")
def healthz():
    ok = "generator" in _state
    return {"status": "ok" if ok else "loading"}


@app.get("/metrics")
def metrics():
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)


@app.post("/v1/generate")
async def generate(req: GenerateRequest, request: Request):
    generator: LlamaGenerator | None = _state.get("generator")
    streamer: TokenStreamer | None = _state.get("streamer")
    if generator is None or streamer is None:
        return _error_stream("model not loaded yet", status_code=503)

    # Deadline propagation (Week 5): the gateway sends the caller's
    # remaining time budget as an absolute epoch-ms deadline. A worker that
    # picks up an already-expired request drops it immediately instead of
    # spending seconds generating a response nobody is waiting for anymore.
    deadline_header = request.headers.get("x-deadline-epoch-ms")
    if deadline_header is not None:
        try:
            deadline_ms = float(deadline_header)
        except ValueError:
            deadline_ms = None
        if deadline_ms is not None and time.time() * 1000 >= deadline_ms:
            return _error_stream("deadline exceeded", status_code=504)

    async def event_stream():
        REQUESTS_TOTAL.inc()
        IN_FLIGHT.inc()
        start = time.perf_counter()
        index = 0
        try:
            async for token in streamer.stream_tokens(req.prompt, req.max_tokens, req.temperature):
                yield _sse(TokenChunk(token=token, index=index))
                index += 1
        finally:
            latency_s = time.perf_counter() - start
            GENERATION_LATENCY.observe(latency_s)
            TOKENS_GENERATED.observe(index)
            IN_FLIGHT.dec()
        yield _sse(
            GenerateDoneEvent(
                model_version=generator.model_version,
                latency_ms=latency_s * 1000,
                tokens_generated=index,
            )
        )

    return StreamingResponse(event_stream(), media_type="text/event-stream")


def _sse(model) -> str:
    return f"data: {model.model_dump_json()}\n\n"


def _error_stream(message: str, status_code: int) -> StreamingResponse:
    body = f"data: {json.dumps({'error': message})}\n\n"
    return StreamingResponse(
        iter([body]), media_type="text/event-stream", status_code=status_code
    )
