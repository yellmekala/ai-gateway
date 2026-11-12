# Plan 11.6: CloudWatch alarms for budget denials, provider error rate, reconciliation lag and outbox lag.
#
# The gateway exposes Prometheus metrics only (Phase 10); it has no CloudWatch dependency and gets none. A collector
# sidecar (ADOT) scrapes localhost:9464 and writes the declared metrics as embedded metric format into namespace
# AIGateway, with the same bounded dimensions as Prometheus (status, provider): no tenant, no request id.
# Counters are converted to per-interval deltas by the exporter, so Sum over a period is "how many in that period".
#
# The same thresholds as deploy/prometheus/rules/gateway.rules.yml, which are starting values sized to a
# demonstration, not tuned against traffic. Owners and runbook sections are the Prometheus rules' (docs/RUNBOOK.md).
# Not yet seen firing in AWS: nothing here has been applied (offline first). The forced scenarios are in README.md.

locals {
  adot_config = yamlencode({
    receivers = {
      prometheus = {
        config = {
          scrape_configs = [{
            job_name        = "gateway"
            scrape_interval = "15s"
            metrics_path    = "/actuator/prometheus"
            static_configs  = [{ targets = ["localhost:9464"] }]
          }]
        }
      }
    }
    processors = {
      # One name whatever the receiver does with a counter's _total suffix, so the alarms below are not version-bound.
      metricstransform = {
        transforms = [{
          include    = "^gateway_invocations(_total)?$"
          match_type = "regexp"
          action     = "update"
          new_name   = "gateway_invocations"
        }]
      }
      batch = {}
    }
    exporters = {
      awsemf = {
        namespace               = "AIGateway"
        log_group_name          = "/ecs/${var.name}/metrics"
        dimension_rollup_option = "NoDimensionRollup"
        metric_declarations = [
          { dimensions = [["status"], ["provider", "status"]], metric_name_selectors = ["^gateway_invocations$"] },
          { dimensions = [[]], metric_name_selectors = [
            "^gateway_budget_reconcile_last_success_age_seconds$",
            "^gateway_outbox_oldest_pending_age_seconds$",
          ] },
        ]
      }
    }
    service = {
      pipelines = {
        metrics = { receivers = ["prometheus"], processors = ["metricstransform", "batch"], exporters = ["awsemf"] }
      }
    }
  })

  provider_failure_statuses = ["RETRYABLE_FAILURE", "UNKNOWN_OUTCOME", "PROVIDER_CONTRACT_FAILURE", "NOT_SENT",
  "PARTIAL_STREAM"]
  provider_success_statuses = ["OK", "FALLBACK_OK"]
}

resource "aws_cloudwatch_log_group" "metrics" {
  name              = "/ecs/${var.name}/metrics"
  retention_in_days = 3
}

resource "aws_iam_role_policy" "task_metrics" {
  name = "write-own-metrics"
  role = aws_iam_role.task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams"]
      Resource = "${aws_cloudwatch_log_group.metrics.arn}:*"
    }]
  })
}

resource "aws_sns_topic" "alarms" {
  name = "${var.name}-alarms"
}

resource "aws_sns_topic_subscription" "email" {
  count     = var.alarm_email == "" ? 0 : 1
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = var.alarm_email
}

resource "aws_cloudwatch_metric_alarm" "budget_denials" {
  alarm_name          = "${var.name}-GatewayBudgetDenials"
  alarm_description   = "owner=budget-oncall. Calls refused by the budget. docs/RUNBOOK.md#gatewaybudgetdenials"
  namespace           = "AIGateway"
  metric_name         = "gateway_invocations"
  dimensions          = { status = "BUDGET_BLOCKED" }
  statistic           = "Sum"
  period              = 60
  evaluation_periods  = 2
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "provider_error_ratio" {
  alarm_name          = "${var.name}-GatewayProviderErrorRatio"
  alarm_description   = "owner=gateway-oncall. Over 20% of provider-bound calls failed. docs/RUNBOOK.md#gatewayprovidererrorratio"
  evaluation_periods  = 2
  threshold           = 0.2
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]

  dynamic "metric_query" {
    for_each = concat(local.provider_failure_statuses, local.provider_success_statuses)
    content {
      id = lower(replace(metric_query.value, "_", ""))
      metric {
        namespace   = "AIGateway"
        metric_name = "gateway_invocations"
        dimensions  = { status = metric_query.value }
        stat        = "Sum"
        period      = 60
      }
    }
  }

  metric_query {
    id          = "ratio"
    label       = "provider failure ratio"
    return_data = true
    expression = format("IF((%s) > 0, (%s) / (%s), 0)",
      join(" + ", [for s in concat(local.provider_failure_statuses, local.provider_success_statuses) : "FILL(${lower(replace(s, "_", ""))}, 0)"]),
      join(" + ", [for s in local.provider_failure_statuses : "FILL(${lower(replace(s, "_", ""))}, 0)"]),
    join(" + ", [for s in concat(local.provider_failure_statuses, local.provider_success_statuses) : "FILL(${lower(replace(s, "_", ""))}, 0)"]))
  }
}

resource "aws_cloudwatch_metric_alarm" "reconcile_stale" {
  alarm_name          = "${var.name}-GatewayBudgetReconcileStale"
  alarm_description   = "owner=budget-oncall. No clean reconciliation run for over 2 minutes. docs/RUNBOOK.md#gatewaybudgetreconcilestale"
  namespace           = "AIGateway"
  metric_name         = "gateway_budget_reconcile_last_success_age_seconds"
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 2
  threshold           = 120 # the reconciler runs every 60s by default in this deployment
  comparison_operator = "GreaterThanThreshold"
  # Missing means the sidecar or the gateway is not reporting: that is itself a problem worth a page.
  treat_missing_data = "breaching"
  alarm_actions      = [aws_sns_topic.alarms.arn]
  ok_actions         = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "outbox_lag" {
  alarm_name          = "${var.name}-GatewayOutboxLag"
  alarm_description   = "owner=usage-platform-oncall. Oldest unpublished outbox row older than 30s. docs/RUNBOOK.md#gatewayoutboxlag"
  namespace           = "AIGateway"
  metric_name         = "gateway_outbox_oldest_pending_age_seconds"
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 2
  threshold           = 30
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]
}
