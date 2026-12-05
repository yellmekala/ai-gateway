# Plan 11.4: Postgres with pgvector, and Redis for the budget projection and the cache.
#
# RDS for PostgreSQL 17 ships the vector extension; Flyway's V1 migration runs CREATE EXTENSION at the gateway's
# first start, as it does locally. The master password is managed by RDS in Secrets Manager
# (manage_master_user_password): Terraform never sees it and it is not in state.
#
# Restore is tested, not assumed: README.md has the restore drill (point-in-time restore to a new instance, then the
# gateway's ledger checks against it). Backups are kept 7 days.

resource "aws_db_subnet_group" "main" {
  name       = var.name
  subnet_ids = aws_subnet.private[*].id
}

resource "aws_db_instance" "main" {
  identifier                  = var.name
  engine                      = "postgres"
  engine_version              = "17"
  instance_class              = var.db_instance_class
  allocated_storage           = 20
  storage_type                = "gp3"
  storage_encrypted           = true
  db_name                     = "gateway"
  username                    = "gateway"
  manage_master_user_password = true
  db_subnet_group_name        = aws_db_subnet_group.main.name
  vpc_security_group_ids      = [aws_security_group.data.id]
  publicly_accessible         = false
  multi_az                    = false
  backup_retention_period     = 7
  deletion_protection         = var.deletion_protection
  skip_final_snapshot         = !var.deletion_protection
  final_snapshot_identifier   = var.deletion_protection ? "${var.name}-final" : null
  copy_tags_to_snapshot       = true
  auto_minor_version_upgrade  = true
}

# Two Redis groups, as locally: the budget projection fails closed and the cache fails open (ADR-3), so they must not
# share a failure. Transit encryption and an auth token on both; the tokens are generated and stored in Secrets
# Manager as complete rediss:// URLs, which is the form the gateway reads.

resource "aws_elasticache_subnet_group" "main" {
  name       = var.name
  subnet_ids = aws_subnet.private[*].id
}

resource "random_password" "redis" {
  for_each         = toset(["budget", "cache"])
  length           = 48
  special          = false
  override_special = ""
}

resource "aws_elasticache_replication_group" "redis" {
  for_each                   = toset(["budget", "cache"])
  replication_group_id       = "${var.name}-${each.key}"
  description                = "ai-gateway ${each.key} Redis"
  engine                     = "redis"
  engine_version             = "7.1"
  node_type                  = var.redis_node_type
  num_cache_clusters         = 1
  port                       = 6379
  subnet_group_name          = aws_elasticache_subnet_group.main.name
  security_group_ids         = [aws_security_group.data.id]
  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  auth_token                 = random_password.redis[each.key].result
  automatic_failover_enabled = false
  # The cache is excluded from backups (CLAUDE.md, cache controls); the budget projection is rebuilt from Postgres.
  snapshot_retention_limit = 0
}
