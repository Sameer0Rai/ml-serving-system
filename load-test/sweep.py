"""Week 4: sweep MAX_BATCH x MAX_WAIT_MS against the fast-path worker's
dynamic batcher and record the throughput/latency curve.

For each combination this reconfigures the *already running* worker via
its /admin/batch-config endpoint (no restart needed), runs a fixed k6
load against it, and reads back the achieved average batch size from
/admin/batch-stats alongside k6's own throughput/latency numbers.

Stdlib only, on purpose: this is a one-off orchestration script, not
product code, so it has no reason to add a dependency (requests/httpx)
that workers/fast-path's own venv doesn't already carry.

Usage:
    python load-test/sweep.py
Requires: the fast-path worker already running on :8001, k6 on PATH (or
set K6_BIN).
"""
import json
import os
import pathlib
import subprocess
import time
import urllib.request

WORKER_BASE = "http://localhost:8001"
K6_BIN = "k6"
TARGET_SCRIPT = "load-test/k6/baseline.js"
VUS = int(os.environ.get("SWEEP_VUS", "100"))
DURATION = "10s"

MAX_BATCH_VALUES = [int(v) for v in os.environ.get("SWEEP_MAX_BATCH_VALUES", "8,32,128").split(",")]
MAX_WAIT_MS_VALUES = [0, 1, 2, 5, 10, 25, 50, 100]

OUT_DIR = pathlib.Path(os.environ.get("SWEEP_OUT_DIR", "load-test/results/week4-sweep"))


def _post(path: str, payload: dict) -> dict:
    req = urllib.request.Request(
        WORKER_BASE + path,
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read())


def _get(path: str) -> dict:
    with urllib.request.urlopen(WORKER_BASE + path, timeout=10) as resp:
        return json.loads(resp.read())


def run_one(max_batch: int, max_wait_ms: float) -> dict:
    _post("/admin/batch-config", {"max_batch": max_batch, "max_wait_ms": max_wait_ms})
    time.sleep(0.2)  # let any in-flight batch from the previous combo drain

    summary_path = OUT_DIR / f"raw_b{max_batch}_w{max_wait_ms}.json"
    subprocess.run(
        [
            K6_BIN,
            "run",
            "--vus",
            str(VUS),
            "--duration",
            DURATION,
            "--summary-export",
            str(summary_path),
            TARGET_SCRIPT,
        ],
        check=True,
        capture_output=True,
    )

    stats = _get("/admin/batch-stats")
    summary = json.loads(summary_path.read_text())
    duration_metrics = summary["metrics"]["http_req_duration"]
    reqs_metrics = summary["metrics"]["http_reqs"]

    return {
        "max_batch": max_batch,
        "max_wait_ms": max_wait_ms,
        "throughput_rps": round(reqs_metrics["rate"], 1),
        "request_count": reqs_metrics["count"],
        "p50_ms": round(duration_metrics["med"], 2),
        "p90_ms": round(duration_metrics["p(90)"], 2),
        "p95_ms": round(duration_metrics["p(95)"], 2),
        "max_ms": round(duration_metrics["max"], 2),
        "avg_batch_size_achieved": round(stats["avg_batch_size"], 2),
    }


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    results = []
    total = len(MAX_BATCH_VALUES) * len(MAX_WAIT_MS_VALUES)
    n = 0
    for max_batch in MAX_BATCH_VALUES:
        for max_wait_ms in MAX_WAIT_MS_VALUES:
            n += 1
            print(f"[{n}/{total}] max_batch={max_batch} max_wait_ms={max_wait_ms} ...")
            row = run_one(max_batch, max_wait_ms)
            print(f"  -> {row}")
            results.append(row)

    (OUT_DIR / "sweep_results.json").write_text(json.dumps(results, indent=2))
    print(f"\nWrote {len(results)} rows to {OUT_DIR / 'sweep_results.json'}")


if __name__ == "__main__":
    main()
