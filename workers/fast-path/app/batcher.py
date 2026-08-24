"""Dynamic request batching.

An asyncio.Queue collects (texts, future) pairs from concurrent HTTP
requests. A single background loop pulls up to max_batch items, or
whatever has arrived within max_wait_ms of the first item in an empty
batch -- whichever comes first -- concatenates their texts into one ONNX
Runtime forward pass, and fans the results back out to each waiting
future.

The tradeoff this exists to make visible: raising max_wait_ms lets more
concurrent requests coalesce into a single forward pass (higher
throughput, since a batch of N costs nowhere near N times a batch of 1 on
this model), but every request now waits up to max_wait_ms before its
batch even starts, which raises latency. There's a knee in that curve --
see load-test/results/week4-sweep.md for the measured one.
"""
import asyncio
import time
from dataclasses import dataclass, field
from typing import Callable, List, Tuple


@dataclass
class _PendingRequest:
    texts: List[str]
    future: asyncio.Future


@dataclass
class BatcherStats:
    total_batches: int = 0
    total_items: int = 0

    @property
    def avg_batch_size(self) -> float:
        return self.total_items / self.total_batches if self.total_batches else 0.0


class DynamicBatcher:
    def __init__(
        self,
        classify_fn: Callable[[List[str]], Tuple[list, float]],
        max_batch: int,
        max_wait_ms: float,
    ):
        self.classify_fn = classify_fn
        self.max_batch = max_batch
        self.max_wait_ms = max_wait_ms
        self.stats = BatcherStats()
        self._queue: asyncio.Queue[_PendingRequest] = asyncio.Queue()
        self._task: asyncio.Task | None = None
        self._loop: asyncio.AbstractEventLoop | None = None

    def configure(self, max_batch: int, max_wait_ms: float, reset_stats: bool = True) -> None:
        self.max_batch = max_batch
        self.max_wait_ms = max_wait_ms
        if reset_stats:
            self.stats = BatcherStats()

    async def start(self) -> None:
        self._loop = asyncio.get_running_loop()
        self._task = asyncio.create_task(self._run())

    async def stop(self) -> None:
        if self._task is not None:
            self._task.cancel()

    async def submit(self, texts: List[str]):
        """Returns (results, worker_latency_ms, batch_size) once this request's batch completes."""
        future = self._loop.create_future()
        await self._queue.put(_PendingRequest(texts=texts, future=future))
        return await future

    def queue_depth(self) -> int:
        """Items waiting in the queue right now -- for the Week 6 /metrics gauge."""
        return self._queue.qsize()

    async def _run(self) -> None:
        while True:
            first = await self._queue.get()
            batch = [first]
            deadline = time.monotonic() + self.max_wait_ms / 1000.0

            while len(batch) < self.max_batch:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                try:
                    batch.append(await asyncio.wait_for(self._queue.get(), timeout=remaining))
                except asyncio.TimeoutError:
                    break

            await self._process_batch(batch)

    async def _process_batch(self, batch: List[_PendingRequest]) -> None:
        all_texts: List[str] = []
        spans: List[Tuple[int, int]] = []
        for item in batch:
            start = len(all_texts)
            all_texts.extend(item.texts)
            spans.append((start, len(all_texts)))

        try:
            # ONNX Runtime releases the GIL during the actual forward pass,
            # so running it in a thread pool executor doesn't block other
            # requests from being queued while this batch is inferring.
            results, latency_ms = await self._loop.run_in_executor(
                None, self.classify_fn, all_texts
            )
        except Exception as exc:  # noqa: BLE001 -- fan the same failure out to every waiter
            for item in batch:
                if not item.future.done():
                    item.future.set_exception(exc)
            return

        self.stats.total_batches += 1
        self.stats.total_items += len(all_texts)

        for (start, end), item in zip(spans, batch):
            if not item.future.done():
                item.future.set_result((results[start:end], latency_ms, len(batch)))
