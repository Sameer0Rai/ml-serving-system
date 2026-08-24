import json
import pathlib
import time

import numpy as np
import onnxruntime as ort
from transformers import AutoTokenizer


class IntentClassifier:
    """Loads a quantized ONNX intent-classification checkpoint (Banking77 or
    CLINC150, whichever train.py/export_onnx.py produced at model_dir) and
    runs inference.

    Week 1: no cross-request batching. Each call to classify() runs exactly
    one ONNX Runtime forward pass for the texts it was given. The dynamic
    batching engine that accumulates concurrent requests from *different*
    callers into one forward pass is a later addition (see the batcher
    milestone in docs/PLAN.md) and will sit in front of this class rather
    than change it.
    """

    def __init__(self, model_dir: str):
        model_path = pathlib.Path(model_dir)
        onnx_file = model_path / "model_int8.onnx"
        if not onnx_file.exists():
            raise FileNotFoundError(
                f"{onnx_file} not found. Run export_onnx.py to produce it."
            )

        self.tokenizer = AutoTokenizer.from_pretrained(model_path)
        self.session = ort.InferenceSession(
            str(onnx_file), providers=["CPUExecutionProvider"]
        )
        self.input_names = {i.name for i in self.session.get_inputs()}
        self.labels = json.loads((model_path / "labels.json").read_text())
        self.model_version = model_path.name

    def classify(self, texts: list[str]) -> tuple[list[dict], float]:
        start = time.perf_counter()
        encoded = self.tokenizer(
            texts, padding=True, truncation=True, max_length=64, return_tensors="np"
        )
        onnx_inputs = {
            name: encoded[name].astype(np.int64)
            for name in ("input_ids", "attention_mask", "token_type_ids")
            if name in self.input_names and name in encoded
        }
        (logits,) = self.session.run(["logits"], onnx_inputs)
        exp = np.exp(logits - logits.max(axis=-1, keepdims=True))
        probs = exp / exp.sum(axis=-1, keepdims=True)
        top_idx = probs.argmax(axis=-1)

        results = [
            {
                "label": self.labels[int(idx)],
                "label_id": int(idx),
                "score": float(probs[row, idx]),
            }
            for row, idx in enumerate(top_idx)
        ]
        latency_ms = (time.perf_counter() - start) * 1000
        return results, latency_ms
