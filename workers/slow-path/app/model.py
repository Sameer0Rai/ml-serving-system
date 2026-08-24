import pathlib
import threading
from typing import Iterator

from llama_cpp import Llama


class LlamaGenerator:
    """Loads a GGUF chat model via llama-cpp-python and generates a
    streaming completion.

    llama-cpp-python calls straight into the C++ library and blocks the
    calling thread for the whole generation -- the same problem
    app/batcher.py (fast-path) solves via run_in_executor for a single ONNX
    forward pass. Slow-path bridges this differently (see app/streamer.py):
    a background thread drives generate_stream() and pushes tokens onto an
    asyncio.Queue, because an LLM generation is one long-lived call per
    request -- there's no batching across requests here this week, unlike
    fast-path's accumulate-then-batch shape.
    """

    def __init__(self, model_path: str, n_ctx: int = 2048, n_threads: int = 2):
        path = pathlib.Path(model_path)
        if not path.exists():
            raise FileNotFoundError(f"{path} not found")
        # llama.cpp holds internal KV-cache state per Llama instance and
        # isn't safe for concurrent calls from multiple threads. The lock
        # keeps slow-path's real concurrency at 1 even if two requests reach
        # here at once -- defense in depth; the gateway's fair-queue
        # concurrency cap for slow-path is already configured to 1.
        self._lock = threading.Lock()
        self.model_version = path.stem
        self._llm = Llama(
            model_path=str(path),
            n_ctx=n_ctx,
            n_threads=n_threads,
            verbose=False,
        )

    def generate_stream(
        self, prompt: str, max_tokens: int, temperature: float, stop_event: threading.Event
    ) -> Iterator[str]:
        with self._lock:
            stream = self._llm.create_chat_completion(
                messages=[{"role": "user", "content": prompt}],
                max_tokens=max_tokens,
                temperature=temperature,
                stream=True,
            )
            for chunk in stream:
                if stop_event.is_set():
                    break
                delta = chunk["choices"][0]["delta"]
                token = delta.get("content")
                if token:
                    yield token
