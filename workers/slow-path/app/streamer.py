"""Bridges a blocking, synchronous token generator onto an asyncio.Queue so
a FastAPI async endpoint can drain it as it arrives, without blocking the
event loop for the whole generation.

Not a batcher (contrast with app/batcher.py on fast-path): each call here
is a single-request producer/consumer pair -- a dedicated background thread
per generation, feeding a dedicated queue -- because slow-path serves one
generation at a time this week, not many concatenated into one forward
pass.
"""
import asyncio
import threading
from typing import AsyncIterator, Callable, Iterator

_STOP = object()


class TokenStreamer:
    def __init__(
        self, generate_fn: Callable[[str, int, float, threading.Event], Iterator[str]]
    ):
        self._generate_fn = generate_fn

    async def stream_tokens(
        self, prompt: str, max_tokens: int, temperature: float
    ) -> AsyncIterator[str]:
        loop = asyncio.get_running_loop()
        queue: asyncio.Queue = asyncio.Queue()
        stop_event = threading.Event()

        def _worker() -> None:
            try:
                for token in self._generate_fn(prompt, max_tokens, temperature, stop_event):
                    loop.call_soon_threadsafe(queue.put_nowait, token)
                    if stop_event.is_set():
                        break
            except Exception as exc:  # noqa: BLE001 -- surfaced to the consumer below
                loop.call_soon_threadsafe(queue.put_nowait, exc)
            finally:
                loop.call_soon_threadsafe(queue.put_nowait, _STOP)

        thread = threading.Thread(target=_worker, daemon=True)
        thread.start()

        try:
            while True:
                item = await queue.get()
                if item is _STOP:
                    break
                if isinstance(item, Exception):
                    raise item
                yield item
        finally:
            # Covers early termination (client disconnect, deadline hit
            # downstream): tells the background thread to stop pulling more
            # tokens from llama.cpp after the one it's currently producing.
            stop_event.set()
