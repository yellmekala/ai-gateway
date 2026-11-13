#!/usr/bin/env bash
# Plan 14.2 (ADR-23): run the retrieval harness on the fixed question set and print the report.
#
# Today this measures the stand-in embedders only (no network, no cost), which tests the harness, not a model.
# A real before/after plugs the gateway's embedding model and a fine-tuned one into RetrievalHarness.measure();
# both figures then come from the same set, the same sweep and the configured threshold (0.95).
#
# Usage: scripts/embedding_eval.sh
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"
./mvnw -q -B -ntp -pl gateway-eval -am install -DskipITs -Dtest='RetrievalHarnessTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
cat gateway-eval/target/retrieval-report.txt
