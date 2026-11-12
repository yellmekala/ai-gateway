# Plan 11.10: GitHub Actions reaches AWS through OIDC. No access key is stored in GitHub or anywhere else.
#
# One role, read-only, for `terraform plan` from CI on main. It can read the account and the state bucket, never
# change anything. `apply` and `destroy` are run by the owner, from their own session, with explicit approval: there is
# no role that lets CI change the deployment. Created only when github_repository is set.

resource "aws_iam_openid_connect_provider" "github" {
  count          = var.github_repository == "" ? 0 : 1
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_iam_policy_document" "github_plan_assume" {
  count = var.github_repository == "" ? 0 : 1
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github[0].arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    # This repository's main branch only: not forks, not pull requests, not other branches.
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository}:ref:refs/heads/main"]
    }
  }
}

resource "aws_iam_role" "github_plan" {
  count                = var.github_repository == "" ? 0 : 1
  name                 = "${var.name}-github-plan"
  assume_role_policy   = data.aws_iam_policy_document.github_plan_assume[0].json
  max_session_duration = 3600
}

resource "aws_iam_role_policy_attachment" "github_plan_readonly" {
  count      = var.github_repository == "" ? 0 : 1
  role       = aws_iam_role.github_plan[0].name
  policy_arn = "arn:aws:iam::aws:policy/ReadOnlyAccess"
}
