#!/usr/bin/env bash
# Plan 14.2 (ADR-23): submit the embedding fine-tune job. PRINTS THE COMMAND ONLY unless CONFIRM_SPEND=yes.
#
# Preconditions, all the owner's:
#   1. A real corpus of (query, positive) pairs as JSON Lines. There is none in this repository, on purpose.
#   2. terraform apply with -var enable_embedding_finetune=true (creates the bucket and the role).
#   3. Explicit approval of the spend: one ml.g5.xlarge for at most an hour (StoppingCondition).
#
# Usage:
#   scripts/sagemaker_finetune.sh <corpus-dir> <training-image-uri> [base-model]
#   CONFIRM_SPEND=yes scripts/sagemaker_finetune.sh ...      # actually uploads and submits
set -euo pipefail

corpus="${1:?corpus directory of *.jsonl required}"
image="${2:?training image URI required (a Hugging Face PyTorch training image for your region)}"
base_model="${3:-BAAI/bge-base-en-v1.5}"
here="$(cd "$(dirname "$0")/.." && pwd)"

ls "$corpus"/*.jsonl >/dev/null 2>&1 || { echo "no *.jsonl in $corpus: a fine-tune needs a real corpus" >&2; exit 2; }

bucket="$(terraform -chdir="$here/infra/terraform" output -raw finetune_bucket 2>/dev/null || true)"
role="$(terraform -chdir="$here/infra/terraform" output -raw finetune_role_arn 2>/dev/null || true)"
if [[ -z "$bucket" || -z "$role" ]]; then
  bucket="<finetune_bucket>"
  role="<finetune_role_arn>"
  echo "note: no Terraform outputs (not applied, or enable_embedding_finetune=false); placeholders shown" >&2
fi

job="ai-gateway-embed-$(date -u +%Y%m%d%H%M%S)"
work="$(mktemp -d)"
tar -czf "$work/source.tar.gz" -C "$here/infra/sagemaker" train.py
sed -e "s|\${JOB_NAME}|$job|g" -e "s|\${ROLE_ARN}|$role|g" -e "s|\${TRAINING_IMAGE}|$image|g" \
    -e "s|\${BASE_MODEL}|$base_model|g" -e "s|\${BUCKET}|$bucket|g" \
    "$here/infra/sagemaker/training-job.json" | grep -v '"_comment"' > "$work/job.json"

cmds=(
  "aws s3 cp $work/source.tar.gz s3://$bucket/code/source.tar.gz"
  "aws s3 sync $corpus s3://$bucket/corpus/ --exclude '*' --include '*.jsonl'"
  "aws sagemaker create-training-job --cli-input-json file://$work/job.json"
)

if [[ "${CONFIRM_SPEND:-}" != "yes" ]]; then
  echo "DRY RUN. Nothing was uploaded or submitted. With CONFIRM_SPEND=yes this would run:"
  printf '  %s\n' "${cmds[@]}"
  echo "job definition: $work/job.json"
  exit 0
fi

[[ "$bucket" == "<finetune_bucket>" ]] && { echo "refusing: no applied bucket and role" >&2; exit 3; }
for c in "${cmds[@]}"; do
  echo "+ $c"
  eval "$c"
done
echo "submitted $job. Watch: aws sagemaker describe-training-job --training-job-name $job"
echo "Then measure before and after with scripts/embedding_eval.sh. Destroy with terraform when done."
