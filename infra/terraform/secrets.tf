# Plan 11.5: no static credential anywhere.
#
# - AWS access: the task role (ecs.tf). No access key exists for the gateway.
# - Database password: managed by RDS in Secrets Manager; rotation is RDS's (7 days by default).
# - Redis URLs and the cache encryption key: generated here, stored in Secrets Manager, injected into the task as
#   secrets (never as plain environment values in the task definition). They are in Terraform state too, which is why
#   state lives in an encrypted private bucket. Rotation: README.md, "Rotating secrets".
# - OpenAI key (only if routing_models includes an OpenAI model): the secret is created empty here and its value is
#   put by the owner with the CLI, so it is never in Terraform, state, the repository or a log.

resource "aws_secretsmanager_secret" "redis_url" {
  for_each                = toset(["budget", "cache"])
  name                    = "${var.name}/redis-${each.key}-url"
  recovery_window_in_days = 0 # the deploy-record-destroy run deletes immediately; raise for anything kept
}

resource "aws_secretsmanager_secret_version" "redis_url" {
  for_each      = toset(["budget", "cache"])
  secret_id     = aws_secretsmanager_secret.redis_url[each.key].id
  secret_string = "rediss://:${random_password.redis[each.key].result}@${aws_elasticache_replication_group.redis[each.key].primary_endpoint_address}:6379"
}

resource "aws_secretsmanager_secret" "cache_key" {
  name                    = "${var.name}/cache-encryption-key"
  recovery_window_in_days = 0
}

# The gateway expects 32 bytes, base64: generated from random bytes, not from the password above's alphabet.
resource "random_bytes" "cache_key" {
  length = 32
}

resource "aws_secretsmanager_secret_version" "cache_key" {
  secret_id     = aws_secretsmanager_secret.cache_key.id
  secret_string = random_bytes.cache_key.base64
}

resource "aws_secretsmanager_secret" "openai_key" {
  name                    = "${var.name}/openai-api-key"
  description             = "Value put by the owner: aws secretsmanager put-secret-value. Never in Terraform."
  recovery_window_in_days = 0
}
