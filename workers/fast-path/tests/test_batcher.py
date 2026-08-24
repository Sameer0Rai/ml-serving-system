"""Tests for app/batcher.py -- the Week 4 flagship feature (see its module
docstring and load-test/results/week4-sweep.md). Every test drives the
batcher through a fake, synchronous classify_fn rather than a real ONNX
model, so these stay fast and don't need a trained checkpoint on disk.
"""
import asyncio

import pytest

from app.batcher import DynamicBatcher, _PendingRequest


async def _make_batcher(classify_fn, max_batch=8, max_wait_ms=50):
    batcher = DynamicBatcher(classify_fn=classify_fn, max_batch=max_batch, max_wait_ms=max_wait_ms)
    await batcher.start()
    return batcher


def _echo_labels(texts):
    """A stand-in classify_fn: returns one label per input text plus a fixed latency."""
    return ([f"label:{t}" for t in texts], 12.5)


async def test_single_request_is_processed_and_gets_its_own_result():
    batcher = await _make_batcher(_echo_labels)
    try:
        results, latency_ms, batch_size = await batcher.submit(["hello"])
        assert results == ["label:hello"]
        assert latency_ms == 12.5
        assert batch_size == 1
    finally:
        await batcher.stop()


async def test_concurrent_requests_coalesce_into_fewer_forward_passes():
    call_log = []

    def recording_classify(texts):
        call_log.append(list(texts))
        return ([f"label:{t}" for t in texts], 20.0)

    # Generous wait, plenty of headroom -- concurrent submissions should
    # reliably coalesce well within 200ms of real time.
    batcher = await _make_batcher(recording_classify, max_batch=32, max_wait_ms=200)
    try:
        texts = [f"text-{i}" for i in range(20)]
        results = await asyncio.gather(*(batcher.submit([t]) for t in texts))

        # Coalescing happened: far fewer ONNX calls than requests.
        assert len(call_log) < len(texts)
        # Correctness of the span-slicing logic survives regardless of how
        # the 20 requests were split across batches: each request must get
        # back exactly its own label, never another request's.
        for text, (result, _latency, _batch_size) in zip(texts, results):
            assert result == [f"label:{text}"]
    finally:
        await batcher.stop()


async def test_batch_never_exceeds_the_configured_max_batch_size():
    call_log = []

    def recording_classify(texts):
        call_log.append(list(texts))
        return ([f"label:{t}" for t in texts], 5.0)

    batcher = await _make_batcher(recording_classify, max_batch=4, max_wait_ms=200)
    try:
        texts = [f"text-{i}" for i in range(25)]
        await asyncio.gather(*(batcher.submit([t]) for t in texts))

        assert len(call_log) > 0
        assert all(len(call) <= 4 for call in call_log)
    finally:
        await batcher.stop()


async def test_lone_request_flushes_after_max_wait_ms_without_waiting_for_a_full_batch():
    batcher = await _make_batcher(_echo_labels, max_batch=100, max_wait_ms=20)
    try:
        # max_batch=100 is never going to fill with just one request --
        # this must resolve via the max_wait_ms timeout, not hang forever.
        results, _latency, batch_size = await asyncio.wait_for(
            batcher.submit(["solo"]), timeout=1.0
        )
        assert results == ["label:solo"]
        assert batch_size == 1
    finally:
        await batcher.stop()


async def test_exception_in_classify_fn_fans_out_to_every_waiter_in_the_batch():
    def failing_classify(texts):
        raise RuntimeError("onnx runtime blew up")

    batcher = await _make_batcher(failing_classify)
    try:
        loop = asyncio.get_running_loop()
        futures = [loop.create_future() for _ in range(3)]
        batch = [_PendingRequest(texts=[f"t{i}"], future=f) for i, f in enumerate(futures)]

        # Drive _process_batch directly so this test doesn't depend on
        # queue/event-loop timing to land all 3 in the same batch.
        await batcher._process_batch(batch)

        for future in futures:
            assert future.done()
            with pytest.raises(RuntimeError, match="onnx runtime blew up"):
                future.result()
    finally:
        await batcher.stop()


async def test_stats_track_batch_count_and_average_size():
    batcher = await _make_batcher(_echo_labels, max_batch=100, max_wait_ms=200)
    try:
        await asyncio.gather(*(batcher.submit([f"t{i}"]) for i in range(6)))

        assert batcher.stats.total_batches >= 1
        assert batcher.stats.total_items == 6
        assert batcher.stats.avg_batch_size == pytest.approx(
            6 / batcher.stats.total_batches
        )
    finally:
        await batcher.stop()


async def test_configure_resets_stats_by_default():
    batcher = await _make_batcher(_echo_labels)
    try:
        await batcher.submit(["warm-up"])
        assert batcher.stats.total_batches > 0

        batcher.configure(max_batch=16, max_wait_ms=5)

        assert batcher.stats.total_batches == 0
        assert batcher.stats.total_items == 0
        assert batcher.max_batch == 16
        assert batcher.max_wait_ms == 5
    finally:
        await batcher.stop()


async def test_configure_can_preserve_stats_when_asked():
    batcher = await _make_batcher(_echo_labels)
    try:
        await batcher.submit(["warm-up"])
        batches_before = batcher.stats.total_batches

        batcher.configure(max_batch=16, max_wait_ms=5, reset_stats=False)

        assert batcher.stats.total_batches == batches_before
    finally:
        await batcher.stop()
