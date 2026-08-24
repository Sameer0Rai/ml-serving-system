"""Fine-tune all-MiniLM-L6-v2 for intent classification, on either of two
datasets (see --dataset):

    banking77  77 banking-support intents, single domain, closed-world
               (every query is assumed in-scope).
    clinc150   150 intents across 10 everyday domains (banking, travel,
               utilities, small talk, ...) plus an explicit "oos"
               (out-of-scope) class -- broader coverage and a real
               out-of-scope signal, at the cost of a harder 151-way problem.
               See choices.md for why this was added after Banking77 alone.

Usage:
    # Real fine-tune (run this on a GPU box / Colab, or CPU -- see choices.md
    # for measured CPU timings):
    python train.py --dataset banking77 --output-dir checkpoints/banking77-minilm --epochs 16 --warmup-ratio 0.1
    python train.py --dataset clinc150 --output-dir checkpoints/clinc150-minilm --epochs 16 --warmup-ratio 0.1

    # Stub run (no training, just saves a randomly-initialized classification
    # head on top of the pretrained MiniLM encoder). Lets the export/quantize/
    # serve pipeline be built and tested before a real training run exists.
    python train.py --output-dir checkpoints/banking77-minilm --stub

The stub and the real run write the exact same artifact layout
(config.json, model.safetensors, tokenizer files, labels.json), so
export_onnx.py and the serving worker never need to know which one produced
the checkpoint, or which dataset it came from.
"""
import argparse
import json
import pathlib
import socket
import time

import numpy as np
import pandas as pd
import requests
import urllib3.util.connection as urllib3_connection
from datasets import Dataset, DatasetDict
from transformers import (
    AutoModelForSequenceClassification,
    AutoTokenizer,
    DataCollatorWithPadding,
    Trainer,
    TrainingArguments,
)

BASE_MODEL = "sentence-transformers/all-MiniLM-L6-v2"

# Loaded directly as CSV/JSON from GitHub rather than via
# datasets.load_dataset(...), which for both of these would require
# trust_remote_code=True (Hub loading scripts) -- blocked by Claude Code's
# auto-mode safety classifier the first time this was tried (see choices.md,
# 2026-08-22). Plain data files avoid executing any remote code either way.
BANKING77_BASE_URL = (
    "https://raw.githubusercontent.com/PolyAI-LDN/"
    "task-specific-datasets/master/banking_data"
)
CLINC150_DATA_URL = (
    "https://raw.githubusercontent.com/clinc/oos-eval/master/data/data_oos_plus.json"
)

# This network's IPv6 route to raw.githubusercontent.com resets the
# connection during the TLS handshake, while IPv4 to the same host works
# reliably (confirmed directly: `curl -6` fails, `curl -4` succeeds, same
# URL, same moment). urllib3 (via requests) otherwise tries whatever
# getaddrinfo() returns first, which is IPv6 here -- forcing AF_INET is the
# standard workaround. Scoped to this script's own process only.
urllib3_connection.allowed_gai_family = lambda: socket.AF_INET


def load_banking77() -> tuple[DatasetDict, list[str]]:
    train_df = pd.read_csv(f"{BANKING77_BASE_URL}/train.csv")
    test_df = pd.read_csv(f"{BANKING77_BASE_URL}/test.csv")

    label_names = sorted(train_df["category"].unique())
    label2id = {name: i for i, name in enumerate(label_names)}

    def to_dataset(df: pd.DataFrame) -> Dataset:
        return Dataset.from_dict(
            {
                "text": df["text"].tolist(),
                "label": [label2id[c] for c in df["category"]],
            }
        )

    return (
        DatasetDict(train=to_dataset(train_df), test=to_dataset(test_df)),
        label_names,
    )


def _fetch_json_with_retries(url: str, attempts: int = 5) -> dict:
    """A single flaky fetch shouldn't waste a run that's about to spend an
    hour-plus training -- raw.githubusercontent.com has been observed to
    reset the connection under rapid repeated requests (see choices.md).
    """
    last_error: Exception | None = None
    for attempt in range(1, attempts + 1):
        try:
            response = requests.get(url, timeout=30)
            response.raise_for_status()
            return response.json()
        except requests.exceptions.RequestException as exc:
            last_error = exc
            if attempt < attempts:
                delay = 5 * attempt
                print(f"Fetch failed ({exc}), retrying in {delay}s (attempt {attempt}/{attempts}) ...")
                time.sleep(delay)
    raise last_error


def load_clinc150() -> tuple[DatasetDict, list[str]]:
    """CLINC150 "oos_plus" config: the 150 in-scope intents' train/val/test
    splits, each merged with the matching oos_* split (250/100/1000 "oos"
    examples) so the model also learns to recognize out-of-scope queries --
    the CLINC150 paper's standard OOS-aware training setup. val is folded
    into train (train.py doesn't use a separate validation split; test is
    the only held-out set compute_metrics reports against, same as
    Banking77's shape).
    """
    data = _fetch_json_with_retries(CLINC150_DATA_URL)

    in_scope_labels = sorted({label for _, label in data["train"]})
    label_names = in_scope_labels + ["oos"]
    label2id = {name: i for i, name in enumerate(label_names)}

    def to_dataset(in_scope_split: list, oos_split: list) -> Dataset:
        rows = in_scope_split + oos_split
        return Dataset.from_dict(
            {
                "text": [text for text, _ in rows],
                "label": [label2id[label] for _, label in rows],
            }
        )

    train_rows = data["train"] + data["val"]
    train_oos = data["oos_train"] + data["oos_val"]
    return (
        DatasetDict(
            train=to_dataset(train_rows, train_oos),
            test=to_dataset(data["test"], data["oos_test"]),
        ),
        label_names,
    )


DATASET_LOADERS = {
    "banking77": load_banking77,
    "clinc150": load_clinc150,
}


def parse_args():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--dataset", choices=list(DATASET_LOADERS), default="banking77")
    p.add_argument("--output-dir", default="checkpoints/banking77-minilm")
    p.add_argument("--epochs", type=int, default=4)
    p.add_argument("--batch-size", type=int, default=32)
    p.add_argument("--lr", type=float, default=2e-5)
    p.add_argument("--max-length", type=int, default=64)
    p.add_argument(
        "--warmup-ratio",
        type=float,
        default=0.1,
        help="Fraction of total steps spent linearly warming the LR up from 0 "
        "before the standard decay back to 0 -- a training-stability practice, "
        "not by itself the fix for undertraining (that's --epochs; see "
        "choices.md for why 4 epochs cut training short).",
    )
    p.add_argument(
        "--stub",
        action="store_true",
        help="Skip training; save an untrained checkpoint to prove out the pipeline.",
    )
    return p.parse_args()


def main():
    args = parse_args()
    out_dir = pathlib.Path(args.output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    print(f"Loading {args.dataset} dataset ...")
    raw, label_names = DATASET_LOADERS[args.dataset]()
    num_labels = len(label_names)
    print(f"{num_labels} intents, {len(raw['train'])} train / {len(raw['test'])} test examples")

    print(f"Loading base model {BASE_MODEL} ...")
    tokenizer = AutoTokenizer.from_pretrained(BASE_MODEL)
    model = AutoModelForSequenceClassification.from_pretrained(
        BASE_MODEL, num_labels=num_labels
    )
    model.config.id2label = {i: name for i, name in enumerate(label_names)}
    model.config.label2id = {name: i for i, name in enumerate(label_names)}

    def tokenize(batch):
        return tokenizer(batch["text"], truncation=True, max_length=args.max_length)

    tokenized = raw.map(tokenize, batched=True, remove_columns=["text"])
    collator = DataCollatorWithPadding(tokenizer=tokenizer)

    def compute_metrics(eval_pred):
        logits, labels = eval_pred
        preds = np.argmax(logits, axis=-1)
        accuracy = (preds == labels).mean()
        return {"accuracy": float(accuracy)}

    training_args = TrainingArguments(
        output_dir=str(out_dir / "_trainer_tmp"),
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        per_device_eval_batch_size=args.batch_size,
        learning_rate=args.lr,
        warmup_ratio=args.warmup_ratio,
        eval_strategy="epoch",
        save_strategy="no",
        logging_steps=50,
        report_to=[],
    )

    trainer = Trainer(
        model=model,
        args=training_args,
        train_dataset=tokenized["train"],
        eval_dataset=tokenized["test"],
        data_collator=collator,
        compute_metrics=compute_metrics,
    )

    metrics = {"stub": args.stub}
    if args.stub:
        print("--stub passed: skipping training, saving untrained checkpoint as-is.")
        eval_metrics = trainer.evaluate()
        metrics["eval"] = eval_metrics
        print(f"Untrained baseline accuracy (expected ~= 1/{num_labels}): {eval_metrics}")
    else:
        trainer.train()
        eval_metrics = trainer.evaluate()
        metrics["eval"] = eval_metrics
        print(f"Final eval metrics: {eval_metrics}")

    trainer.save_model(str(out_dir))
    tokenizer.save_pretrained(str(out_dir))
    (out_dir / "labels.json").write_text(json.dumps(label_names, indent=2))
    (out_dir / "train_metadata.json").write_text(json.dumps(metrics, indent=2))
    print(f"Saved checkpoint to {out_dir.resolve()}")


if __name__ == "__main__":
    main()
