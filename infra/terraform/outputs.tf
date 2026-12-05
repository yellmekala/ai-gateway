output "endpoint" {
  description = "Where the gateway answers. Reachable only from allowed_cidrs."
  value       = "${var.certificate_arn == "" ? "http" : "https"}://${aws_lb.main.dns_name}"
}

output "db_endpoint" {
  value = aws_db_instance.main.endpoint
}

output "alarm_topic" {
  value = aws_sns_topic.alarms.arn
}

output "github_plan_role" {
  description = "Set as the repository variable AWS_PLAN_ROLE_ARN to enable the plan workflow."
  value       = length(aws_iam_role.github_plan) == 0 ? "" : aws_iam_role.github_plan[0].arn
}

output "task_bedrock_resources" {
  description = "The only Bedrock ARNs the task role may invoke (bedrock:InvokeModel). Check the region list when the model is an inference profile."
  value       = local.bedrock_resources
}
