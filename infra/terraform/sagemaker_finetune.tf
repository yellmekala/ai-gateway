# Plan 14.2 (ADR-23): what an embedding fine-tune on SageMaker needs, and nothing until it is asked for.
#
# Off by default (enable_embedding_finetune = false): with the default, this file creates no resource, and the
# offline plan in CI shows none. Turning it on creates a private, encrypted bucket for the corpus and the model
# artifacts, and a role SageMaker assumes for one training job. The job itself is not a Terraform resource (training
# jobs are one-off runs, not infrastructure): infra/sagemaker/training-job.json is submitted by
# scripts/sagemaker_finetune.sh, which only prints the command unless told to spend.
#
# Nothing here has been applied. A fine-tune is worth running only with a real corpus and the retrieval harness in
# gateway-eval to judge it (14.2); without both, the honest status is "harness only".

variable "enable_embedding_finetune" {
  description = "Create the bucket and role for an embedding fine-tune (14.2). Needs a real corpus; costs money when a job runs."
  type        = bool
  default     = false
}

locals {
  finetune = var.enable_embedding_finetune ? 1 : 0
}

resource "aws_s3_bucket" "finetune" {
  count         = local.finetune
  bucket        = "${var.name}-embed-finetune-${var.account_id}"
  force_destroy = true # holds a corpus copy and model artifacts only; deploy-record-destroy removes it
}

resource "aws_s3_bucket_public_access_block" "finetune" {
  count                   = local.finetune
  bucket                  = aws_s3_bucket.finetune[0].id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "finetune" {
  count  = local.finetune
  bucket = aws_s3_bucket.finetune[0].id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "finetune" {
  count  = local.finetune
  bucket = aws_s3_bucket.finetune[0].id
  rule {
    id     = "expire-training-data"
    status = "Enabled"
    filter {}
    expiration {
      days = 30
    }
  }
}

data "aws_iam_policy_document" "sagemaker_assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["sagemaker.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "finetune" {
  count              = local.finetune
  name               = "${var.name}-embed-finetune"
  assume_role_policy = data.aws_iam_policy_document.sagemaker_assume.json
}

# Least privilege: this one bucket, its own log group prefix, and pulling the training image. No other data.
data "aws_iam_policy_document" "finetune" {
  count = local.finetune
  statement {
    sid       = "Corpus"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:ListBucket"]
    resources = [aws_s3_bucket.finetune[0].arn, "${aws_s3_bucket.finetune[0].arn}/*"]
  }
  statement {
    sid       = "Logs"
    actions   = ["logs:CreateLogGroup", "logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams"]
    resources = ["arn:aws:logs:${var.region}:${var.account_id}:log-group:/aws/sagemaker/TrainingJobs*"]
  }
  statement {
    sid       = "TrainingImage"
    actions   = ["ecr:GetAuthorizationToken", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
    resources = ["*"]
  }
  statement {
    sid       = "Metrics"
    actions   = ["cloudwatch:PutMetricData"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "cloudwatch:namespace"
      values   = ["/aws/sagemaker/TrainingJobs"]
    }
  }
}

resource "aws_iam_role_policy" "finetune" {
  count  = local.finetune
  name   = "embed-finetune"
  role   = aws_iam_role.finetune[0].id
  policy = data.aws_iam_policy_document.finetune[0].json
}

output "finetune_bucket" {
  description = "Bucket for the fine-tune corpus and artifacts (14.2). Empty unless enable_embedding_finetune."
  value       = var.enable_embedding_finetune ? aws_s3_bucket.finetune[0].bucket : ""
}

output "finetune_role_arn" {
  description = "Role the training job runs as (14.2). Empty unless enable_embedding_finetune."
  value       = var.enable_embedding_finetune ? aws_iam_role.finetune[0].arn : ""
}
