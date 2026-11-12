# Phase 11.10: the reference deployment as code. A reference deployment, not a production one: two gateway tasks
# behind one load balancer, one database instance, two single-node Redis groups. See README.md in this directory.
#
# Nothing in this directory has been applied. `terraform validate` and an offline `plan` run in CI (job terraform in
# .github/workflows/ci.yml); `apply` and `destroy` are run by the owner, with explicit approval, against their own
# account (plan 11.10-11.11).

terraform {
  required_version = ">= 1.9.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.73" # verified 2026-11-12 on the Terraform registry
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.9"
    }
  }

  # State holds generated passwords, so it lives in an encrypted, versioned, private bucket the owner creates first.
  # Partial configuration: bucket, key and region are passed at init (see README.md). CI runs init -backend=false.
  backend "s3" {}
}

provider "aws" {
  region = var.region

  # Offline plan in CI: no account, no credentials. Never set in a real run.
  skip_credentials_validation = var.offline_plan
  skip_requesting_account_id  = var.offline_plan
  skip_metadata_api_check     = var.offline_plan
  access_key                  = var.offline_plan ? "offline-plan-not-a-key" : null
  secret_key                  = var.offline_plan ? "offline-plan-not-a-key" : null

  default_tags {
    tags = {
      project    = "ai-gateway"
      deployment = "reference"
      managed-by = "terraform"
    }
  }
}
