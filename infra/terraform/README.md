# Reference deployment (Phase 11)

This is a **reference deployment**, not a production one. It has two gateway tasks behind one load balancer, one
Postgres instance (single zone), two single-node Redis groups and one NAT gateway. Two tasks show that the gateway is
stateless behind a balancer; they say nothing about capacity or availability.

**Status: written and checked offline, never applied.** CI runs `terraform fmt`, `validate` and a plan with no account
and no credentials (job `terraform`). The owner runs every step below in their own account, with explicit approval.
Each step costs money while the resources exist. No cost figure is given here, because none was measured.

## What it creates

The full list is in `docs/evidence/phase11/terraform-plan.txt` (64 resources).

| Plan item | Resources |
|---|---|
| 11.3 | VPC with 2 public and 2 private subnets, an ALB (HTTP, or HTTPS with `certificate_arn`), an ECS Fargate cluster, and a service with `desired_count = 2`. The target group checks `/actuator/health/readiness` on port 9464. |
| 11.4 | RDS PostgreSQL 16 (encrypted, 7-day backups; Flyway creates the `vector` extension). Two ElastiCache Redis 7.1 groups, `budget` and `cache`, with encryption in transit and at rest and auth tokens. |
| 11.5 | Secrets Manager: the RDS-managed master password (Terraform never sees it), the Redis URLs, the cache key, and an empty OpenAI secret. An execution role reads only those secrets. A task role may call `bedrock:InvokeModel` on one model and nothing else. |
| 11.6 | An ADOT sidecar that scrapes the gateway's Prometheus metrics and writes them to CloudWatch as EMF. Four alarms: budget denials, provider error ratio, reconcile stale, outbox lag. They notify an SNS topic, with an optional email subscription. |
| 11.10 | GitHub OIDC provider and a read-only plan role that trusts only `repo:<owner>/<repo>:ref:refs/heads/main`. |

**Not included, by decision:** Kafka (MSK) and the aggregator. The outbox relay is off, so outbox rows wait in Postgres,
as the Phase 8 design allows. The console and the OTel trace export are also not included.

## Before the first apply (owner, once)

1. Enable model access to **Amazon Nova Micro** in the Bedrock console for the region.
2. Create the state bucket: private, versioned, encrypted.
3. Publish the image: run the `image` workflow with `publish = true`, then note the digest it prints.
4. Write `owner.auto.tfvars`, which is git-ignored by the `*.auto.tfvars` rule. Set `gateway_image` to the digest,
   plus `jwt_issuer`, `jwt_jwk_set_uri`, `allowed_cidrs` (your address /32), `alarm_email` and `github_repository`.

```bash
cd infra/terraform
terraform init -backend-config="bucket=<state-bucket>" -backend-config="key=ai-gateway/reference.tfstate" \
  -backend-config="region=us-east-1" -backend-config="encrypt=true" -backend-config="use_lockfile=true"
terraform plan -out=reference.tfplan
terraform apply reference.tfplan          # owner, with approval
```

## Deploy, record, destroy (11.11, and the 11.7 rebuild)

1. **Apply.** Then wait for both tasks to be healthy in the target group.
2. **Record.** Save each of these to `docs/evidence/phase11/aws/`:
   - one governed call through the ALB, with its ledger row (`psql` through an ECS Exec session, or the ledger
     explorer API);
   - `aws ecs describe-services` output;
   - the target group's health;
   - the four alarms in the OK state;
   - one forced alarm (below);
   - the restore drill (below).
3. **Destroy.** Run `terraform destroy`, then record that it finished with no resources left
   (`terraform state list` prints nothing).
4. **Rebuild (11.7).** Run `terraform apply` again from the same commit, then repeat one governed call.

## Forced alarm scenarios (11.6)

| Alarm | How to force it |
|---|---|
| GatewayBudgetDenials | Give a tenant a tiny budget through the admin API, then call until it is refused. |
| GatewayProviderErrorRatio | Set `GATEWAY_BEDROCK_REGION` to a region where model access is not enabled. Every call is then refused with `AccessDeniedException`. |
| GatewayBudgetReconcileStale | Scale the service to 0. The metric goes missing, and missing counts as breaching for this alarm. |
| GatewayOutboxLag | Relay off, so this alarm fires as soon as an outbox row is older than 30 s. That is expected here: it shows the alarm works and that this deployment has no Kafka. |

Check the metric names before the first apply. The collector renames `gateway_invocations(_total)` to a single name,
but the names reaching CloudWatch have not been seen yet. Look at namespace `AIGateway` in the console after the first
call.

## Restore drill (11.4)

A backup that has never been restored is not proven to restore. Do it during the recorded run:

```bash
aws rds restore-db-instance-to-point-in-time --source-db-instance-identifier ai-gateway \
  --target-db-instance-identifier ai-gateway-restore --use-latest-restorable-time \
  --db-subnet-group-name ai-gateway --vpc-security-group-ids <data-sg> --no-publicly-accessible
# then, against the restored instance:
#   SELECT count(*) FROM invocation_ledger;          -- equals the source at the restore time
#   SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;
aws rds delete-db-instance --db-instance-identifier ai-gateway-restore --skip-final-snapshot
```

## Rotating secrets (11.5)

- **Database password:** rotated by RDS in Secrets Manager. Tasks read it at start, so force a new deployment after
  rotation with `aws ecs update-service --force-new-deployment`.
- **Redis auth tokens:** taint `random_password.redis["budget"]` (or `["cache"]`) and apply. ElastiCache accepts the
  new token with the `ROTATE` strategy. Then force a new deployment.
- **Cache key:** rotating it makes existing cache entries unreadable. They then count as misses, which is safe
  because the cache fails open. Taint `random_bytes.cache_key` and apply.
- **OpenAI key:** run `aws secretsmanager put-secret-value --secret-id ai-gateway/openai-api-key` with the value read
  from your terminal, never a file in this repository. Then force a new deployment.

The Redis tokens and the cache key are in Terraform state. That is why the state bucket is private and encrypted, and
why CI never reads it.
