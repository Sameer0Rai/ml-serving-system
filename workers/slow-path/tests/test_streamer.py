"""Tests for app/streamer.py -- the thread+asyncio.Queue bridge that lets a
blocking llama-cpp-python generator feed an async SSE endpoint (see its
module docstring). Every test drives TokenStreamer through a fake,
synchronous generator function rather than a real GGUF model, so these
stay fast and don't need a model file on disk.
"""
import pytest

from app.streamer import TokenStreamer


async def test_tokens_are_yielded_in_order():
    def generate_fn(prompt, max_tokens, temperature, stop_event):
        for token in ["Hello", ",", " world", "!"]:
            yield token

    streamer = TokenStreamer(generate_fn)
    tokens = [t async for t in streamer.stream_tokens("hi", 10, 0.7)]

    assert tokens == ["Hello", ",", " world", "!"]


async def test_generation_args_are_forwarded_to_the_generate_fn():
    seen = {}

    def generate_fn(prompt, max_tokens, temperature, stop_event):
        seen["prompt"] = prompt
        seen["max_tokens"] = max_tokens
        seen["temperature"] = temperature
        yield "ok"

    streamer = TokenStreamer(generate_fn)
    async for _ in streamer.stream_tokens("summarize this", 42, 0.3):
        pass

    assert seen == {"prompt": "summarize this", "max_tokens": 42, "temperature": 0.3}


async def test_exception_raised_mid_generation_is_propagated_to_the_consumer():
    def generate_fn(prompt, max_tokens, temperature, stop_event):
        yield "partial"
        raise RuntimeError("llama.cpp blew up")

    streamer = TokenStreamer(generate_fn)
    collected = []
    with pytest.raises(RuntimeError, match="llama.cpp blew up"):
        async for token in streamer.stream_tokens("hi", 10, 0.7):
            collected.append(token)

    assert collected == ["partial"]


async def test_closing_the_stream_early_sets_the_stop_event():
    """Covers the documented early-termination path: a client disconnect or
    a deadline hit downstream must signal the shared stop_event so a
    well-behaved generate_fn (real llama.cpp generation included) can stop
    doing expensive work early, rather than run to completion unobserved.

    This only asserts the property stream_tokens() actually guarantees --
    that stop_event.is_set() becomes true, synchronously, once the stream
    is closed. It deliberately does not assert on *when* the background
    worker thread's own generator notices that (see streamer.py: both the
    worker loop and generate_fn itself may check stop_event, and which one
    "wins" that race depends on how far the worker thread has run ahead of
    the consumer -- not something this module controls or promises).
    """
    captured: dict = {}

    def generate_fn(prompt, max_tokens, temperature, stop_event):
        captured["stop_event"] = stop_event
        for i in range(1000):
            yield f"tok{i}"

    streamer = TokenStreamer(generate_fn)
    gen = streamer.stream_tokens("hi", 10, 0.7)

    collected = []
    async for token in gen:
        collected.append(token)
        if len(collected) == 3:
            break
    # Explicit, awaited close (rather than relying on GC/event-loop
    # finalization timing) so the generator's finally block -- which sets
    # stop_event -- runs deterministically before we return here.
    await gen.aclose()

    assert collected == ["tok0", "tok1", "tok2"]
    assert captured["stop_event"].is_set()


async def test_empty_generation_yields_no_tokens():
    def generate_fn(prompt, max_tokens, temperature, stop_event):
        return
        yield  # pragma: no cover -- makes this a generator function

    streamer = TokenStreamer(generate_fn)
    tokens = [t async for t in streamer.stream_tokens("hi", 10, 0.7)]

    assert tokens == []
