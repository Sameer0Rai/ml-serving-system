# Week 4: dynamic batching sweep

## Methodology

Two sweeps, both via `load-test/sweep.py` against the fast-path worker
directly (no gateway in front, matching Week 1's baseline methodology).
The script reconfigures the *running* worker through `/admin/batch-config`
between runs -- no restart needed -- and reads the achieved average batch
size back from `/admin/batch-stats` alongside k6's own numbers.

- **Sweep A (headline): 100 VUs**, `max_batch` in {8, 32, 128} x
  `max_wait_ms` in {0, 1, 2, 5, 10, 25, 50, 100}, 10s per combination, 24
  runs total. High concurrency, meant to stress-test how far batching
  scales.
- **Sweep B (comparison): 20 VUs**, `max_batch = 32` fixed, same
  `max_wait_ms` sweep, 8 runs. Matches the Week 1 baseline's exact
  concurrency (20 VUs) so it can be compared directly against the
  no-batching number: **672.6 req/s, p50 28.25ms** (see
  `load-test/results/week1-baseline.md`).

Same machine, same worker, same stub checkpoint throughout.

## Finding 1: a batcher that isn't batching is worse than no batcher at all

At `max_wait_ms=0`, batches never accumulate (`avg_batch_size_achieved`
stays at 1.0 in every row), and every configuration is *worse* than the
unbatched Week 1 baseline -- at both concurrency levels:

| Concurrency | Config | Throughput | p50 |
|---|---|---|---|
| 20 VUs (Week 1, no batcher) | -- | 672.6 req/s | 28.25 ms |
| 20 VUs, batcher present | batch=32, wait=0ms | 342.5 req/s | 57.17 ms |
| 100 VUs, batcher present | batch=32, wait=0ms | 321.2 req/s | 315.61 ms |

This isn't noise. Before the batcher, FastAPI ran each classify request in
Starlette's thread pool, so multiple requests could genuinely run their
ONNX forward pass concurrently across threads. The batcher replaces that
with a **single consumer loop** pulling one batch at a time -- so even
with `max_wait_ms=0`, every request now funnels through one serialized
point instead of a pool of them. Batching only pays for that
serialization if it actually batches. This is worth stating plainly: the
naive move of "add a batching layer" without tuning it is a regression,
not a free win.

## Finding 2: a tiny accumulation window flips this completely

One millisecond of `max_wait_ms` is enough to reverse Finding 1 entirely,
at both concurrency levels:

| Concurrency | Config | Throughput | p50 | Avg batch achieved |
|---|---|---|---|---|
| 20 VUs (Week 1, no batcher) | -- | 672.6 req/s | 28.25 ms | 1 |
| 20 VUs, batcher | batch=32, wait=1ms | **694.1 req/s** | **27.31 ms** | 9.89 |
| 100 VUs, batcher | batch=32, wait=1ms | **965.4 req/s** | 94.75 ms | 31.72 |

At 20 VUs, `wait=1ms` doesn't just beat `wait=0` -- it slightly beats the
*original unbatched baseline* on both throughput and p50 simultaneously,
by coalescing whatever concurrent requests happen to be in flight (up to
~10 of them) into shared forward passes, for a wait cost small enough to
be within k6's own measurement noise. At 100 VUs there's far more
concurrent demand to draw on, so the same 1ms window fills the batch
further (31.72 avg, near the cap of 32) and throughput climbs to 965 req/s
-- 44% above the Week 1 baseline -- at the cost of real added latency
(94.75ms p50, since more requests now sit stacked behind each other
through the single consumer loop).

## Finding 3: the knee -- and it's not the tradeoff the naive mental model predicts

The intuitive story ("raising `max_wait_ms` trades latency for
throughput, monotonically, forever") is wrong past a certain point. The
20-VU data shows the full curve clearly:

| max_wait_ms | Throughput | p50 | Avg batch achieved |
|---|---|---|---|
| 0 | 342.5 req/s | 57.17 ms | 1.0 |
| **1** | **694.1 req/s** | **27.31 ms** | 9.89 |
| 2 | 570.7 req/s | 33.96 ms | 9.97 |
| 5 | 583.8 req/s | 33.74 ms | 10.01 |
| 10 | 598.4 req/s | 32.44 ms | 9.96 |
| 25 | 355.1 req/s | 53.09 ms | 19.53 |
| 50 | 243.7 req/s | 82.37 ms | 19.9 |
| 100 | 154.6 req/s | 131.68 ms | 20.0 |

Throughput peaks sharply at `wait=1ms`, then **degrades** as `max_wait_ms`
keeps rising -- latency climbs *and* throughput drops together past that
point, not a clean tradeoff of one for the other. The reason is a hard
ceiling the naive model doesn't account for: with k6 running a fixed 20
VUs and no think time, at most ~20 requests can ever be in flight at once
(each VU blocks on its own response before sending another). Batch size
caps out at exactly 20.0 by `wait=100ms` -- the VU count, not
`max_batch=32`. Past the point where a batch already contains everything
currently in flight, more waiting buys **zero** additional coalescing and
is pure dead time added to every request, which is why both metrics get
worse together instead of trading off.

The 100-VU sweep confirms this is about available concurrency, not a
batch-size effect: with 5x the concurrent demand to draw from, the
`max_batch=32` row stays flat and fast (928-977 req/s, p50 95-98ms) across
the *entire* `wait=1ms` to `wait=100ms` range, because there's always
enough backlog to fill a 32-batch almost immediately regardless of how
long the window is allowed to run. The knee's location isn't a fixed
number -- **it's wherever `max_wait_ms` stops being able to find more
concurrent requests than are already available**, and that point scales
with actual concurrent load, not with the `max_batch` ceiling itself.

The 100-VU, `max_batch=128` row shows the same knee from a different
angle: `avg_batch_size_achieved` only reaches ~49 at low waits (there
isn't 128-deep backlog yet), climbs to ~80-99 by `wait=25-50ms` as longer
windows catch more of the 100-VU ceiling, but throughput *falls* over that
same range (790 -> 688 -> 582 req/s) because each individual request is
now waiting up to 50ms before its batch even starts, and batches that
large take proportionally longer to run through the model. Bigger batches
past the point where concurrency can't fill them faster than they're
consumed are pure latency with no throughput upside.

## Practical reading

For this model/workload, on this machine: `max_wait_ms` in the
**1-10ms** range captures nearly all of the achievable throughput gain at
any concurrency level tested, without the runaway latency seen at 25ms+.
`max_batch=32` is a reasonable ceiling -- raising it to 128 only helps if
concurrent demand is consistently high enough to fill it (needs roughly
100+ simultaneous in-flight requests here), and does nothing but add
latency risk otherwise. Neither number is a universal constant; both are
a function of this model's per-item inference cost and the concurrency the
deployment actually sees; the sweep script (`load-test/sweep.py`) is the
answer to "what should they be" for any other combination.

## Full data

Raw per-combination results (throughput, full latency percentiles, and
achieved batch size) for both sweeps:
[week4-sweep/sweep_results.json](week4-sweep/sweep_results.json) (100 VUs,
24 rows) and
[week4-sweep-20vu/sweep_results.json](week4-sweep-20vu/sweep_results.json)
(20 VUs, 8 rows).
