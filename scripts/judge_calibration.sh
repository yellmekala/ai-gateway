#!/usr/bin/env bash
# Plan 14.1 (ADR-22): calibrate the judge against the hand-scored sample, through a running gateway.
#
# PAID when the gateway routes to a real provider: 8 calls at temperature 0, at most 64 output tokens each. Run only
# with explicit approval of the spend. Without CONFIRM_SPEND=yes this prints what it would do and exits.
#
# Usage:
#   GATEWAY_URL=http://localhost:8080 GATEWAY_TOKEN="$(scripts/dev-token.sh tenant-calib GATEWAY_CONSUMER)" \
#     CONFIRM_SPEND=yes scripts/judge_calibration.sh
# Each call's ledger row has idempotency key calib-<run>-<caseKey>; the report prints the prefix.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"
: "${GATEWAY_URL:?GATEWAY_URL required}"
: "${GATEWAY_TOKEN:?GATEWAY_TOKEN required}"

if [[ "${CONFIRM_SPEND:-}" != "yes" ]]; then
  echo "DRY RUN. With CONFIRM_SPEND=yes this sends the 8 hand-scored answers to the judge through $GATEWAY_URL"
  echo "and writes gateway-eval/target/judge-calibration.txt."
  exit 0
fi

./mvnw -q -B -ntp -pl gateway-eval -am install -DskipITs -Dtest='JudgeCalibrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
cat gateway-eval/target/judge-calibration.txt
