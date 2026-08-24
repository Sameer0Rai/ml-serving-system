"""Export a fine-tuned Banking77 MiniLM checkpoint to quantized ONNX.

Usage:
    python export_onnx.py \
        --checkpoint-dir checkpoints/banking77-minilm \
        --output-dir models/banking77-minilm-onnx-int8

Produces a directory containing:
    model.onnx          fp32 export (kept for debugging / re-quantizing)
    model_int8.onnx      dynamically quantized int8 weights (what the worker serves)
    tokenizer files      copied from the checkpoint
    labels.json          copied from the checkpoint
"""
import argparse
import pathlib
import shutil

from onnxruntime.quantization import QuantType, quantize_dynamic
from optimum.onnxruntime import ORTModelForSequenceClassification
from transformers import AutoTokenizer


def parse_args():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--checkpoint-dir", default="checkpoints/banking77-minilm")
    p.add_argument("--output-dir", default="models/banking77-minilm-onnx-int8")
    return p.parse_args()


def main():
    args = parse_args()
    ckpt_dir = pathlib.Path(args.checkpoint_dir)
    out_dir = pathlib.Path(args.output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    if not ckpt_dir.exists():
        raise SystemExit(
            f"Checkpoint dir {ckpt_dir} not found. Run train.py first "
            "(add --stub if you just want to exercise this pipeline)."
        )

    print(f"Exporting {ckpt_dir} to ONNX ...")
    model = ORTModelForSequenceClassification.from_pretrained(ckpt_dir, export=True)
    model.save_pretrained(out_dir)

    tokenizer = AutoTokenizer.from_pretrained(ckpt_dir)
    tokenizer.save_pretrained(out_dir)

    fp32_path = out_dir / "model.onnx"
    int8_path = out_dir / "model_int8.onnx"
    print(f"Quantizing {fp32_path} -> {int8_path} (dynamic int8) ...")
    quantize_dynamic(
        model_input=str(fp32_path),
        model_output=str(int8_path),
        weight_type=QuantType.QInt8,
    )

    labels_src = ckpt_dir / "labels.json"
    if labels_src.exists():
        shutil.copy(labels_src, out_dir / "labels.json")

    fp32_size = fp32_path.stat().st_size / 1e6
    int8_size = int8_path.stat().st_size / 1e6
    print(f"fp32: {fp32_size:.1f} MB, int8: {int8_size:.1f} MB")
    print(f"Saved to {out_dir.resolve()}")


if __name__ == "__main__":
    main()
