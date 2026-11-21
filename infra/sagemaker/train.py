# Copyright (c) 2026 the owner of this repository. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
# Canary: ai-gateway-canary-d55cd71ed1a7467290bf
"""Plan 14.2 (ADR-23): contrastive fine-tune of an open embedding model on (query, positive) pairs.

Runs inside a SageMaker Hugging Face PyTorch training container. Input: the "train" channel, JSON Lines files with
{"query": ..., "positive": ...} per line, built from a real corpus of questions that should share an answer. Output:
the fine-tuned model in SM_MODEL_DIR, which SageMaker uploads to the bucket's artifacts/ prefix.

Loss: MultipleNegativesRankingLoss, which treats the other positives in a batch as negatives, so pairs are enough.
This has not been run. It is the job the harness in gateway-eval (RetrievalHarness) would judge, before and after,
on the fixed question set and on a held-out split of the real corpus.
"""

import argparse
import glob
import json
import os


def read_pairs(directory):
    pairs = []
    for path in sorted(glob.glob(os.path.join(directory, "*.jsonl"))):
        with open(path, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    row = json.loads(line)
                    pairs.append((row["query"], row["positive"]))
    if not pairs:
        raise SystemExit("no training pairs found in " + directory)
    return pairs


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base_model", default="BAAI/bge-base-en-v1.5")
    parser.add_argument("--epochs", type=int, default=1)
    parser.add_argument("--batch_size", type=int, default=32)
    args = parser.parse_args()

    # Imported here so the file can be read and syntax-checked without the training libraries installed.
    from sentence_transformers import InputExample, SentenceTransformer, losses
    from torch.utils.data import DataLoader

    pairs = read_pairs(os.environ.get("SM_CHANNEL_TRAIN", "/opt/ml/input/data/train"))
    model = SentenceTransformer(args.base_model)
    examples = [InputExample(texts=[q, p]) for q, p in pairs]
    loader = DataLoader(examples, shuffle=True, batch_size=args.batch_size)
    loss = losses.MultipleNegativesRankingLoss(model)
    model.fit(train_objectives=[(loader, loss)], epochs=args.epochs, warmup_steps=max(1, len(loader) // 10))
    model.save(os.environ.get("SM_MODEL_DIR", "/opt/ml/model"))
    print("pairs=%d epochs=%d base_model=%s" % (len(pairs), args.epochs, args.base_model))


if __name__ == "__main__":
    main()
