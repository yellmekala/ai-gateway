# Reference deployment (Phase 11)

This is a **reference deployment**, not a production one. It has two gateway tasks behind one load balancer, one
Postgres instance (single zone) and two single-node Redis groups. The NAT gateway is optional (see below). Two tasks
show that the gateway is stateless behind a balancer; they say nothing about capacity or availability.

## Free Plan defaults: Sydney, no NAT, ARM64

The defaults target an AWS Free Plan account in `ap-southeast-2` (Sydney):

- **No NAT gateway (`enable_nat = false`).** The Free Plan blocks NAT gateways, and a NAT is a fixed hourly cost anyway.
  Without it the gateway tasks run in the **public** subnets with a public address (`assign_public_ip = true`) so they
  can reach Bedrock, the JWK set, the image registry, Secrets Manager and CloudWatch. They are still closed: the task
  security group accepts inbound traffic only from the load balancer (ports 8080 and 9464). RDS and Redis stay in the
  private subnets, which have no route to the internet. Set `enable_nat = true` on a paid account to put the tasks back
  in the private subnets behind one NAT gateway. A free S3 gateway endpoint is created in both modes.
- **ARM64 Fargate (`cpu_architecture = "ARM64"`).** The gateway image must then be built for `linux/arm64` (or be a
  multi-arch image). The ADOT sidecar image is multi-arch. Set `cpu_architecture = "X86_64"` for an amd64-only image.
- **Bedrock in Sydney.** Nova is not offered on demand in Sydney, so the default `bedrock_model_id` is the APAC
  cross-region inference profile `apac.amazon.nova-micro-v1:0` (`apac.amazon.nova-lite-v1:0` also works). The task role
  may invoke only that profile in this account and region, plus the base model's foundation-model ARN in the regions in
  `bedrock_foundation_regions`. That list defaults to `["*"]`: **verify the profile's real region list in the Bedrock
  console and narrow it.** The catalogue row `bedrock-nova-micro` still names the plain model id, so calling the profile
  needs a catalogue row (and price row) whose provider model id is the profile id; that is an application migration and
  is not part of this directory.
- **Task environment.** The task gets `SERVER_FORWARD_HEADERS_STRATEGY=framework`, a demo budget ceiling
  (`budget_cost_ceiling_usd`, 0.20), rate limits (`rate_limit_rps` 2, `rate_limit_burst` 5) and `console_origins`.
- **Destroy-safe demo.** `deletion_protection = false`, no final snapshot unless protection is on, secrets recovery
  window 0, log retention 1 day. ElastiCache is kept (two single-node groups, a real hourly cost while it exists); the
  gateway needs Redis for budget and cache, so there is no switch to remove it.
- **Load balancer idle timeout 300 s (`alb_idle_timeout`)**, because streamed completions can be quiet between events.

**Checks.** `terraform fmt -recursive`, `init -backend=false`, `validate`, `terraform test` (mocked AWS provider:
no NAT, ARM64, Sydney, Postgres 17, idle timeout 300, public task addresses), `tflint`, and
`checkov --config-file .checkov.yaml -d .` (deliberate cost choices are skipped there with reasons). There is no
LocalStack environment: ECS, RDS and ELBv2 are Pro-only there, so nothing is applied locally.

**Status: written and checked offline, never applied.** CI runs `terraform fmt`, `validate` and a plan with no account
and no credentials (job `terraform`). The owner runs every step below in their own account, with explicit approval.
Each step costs money while the resources exist. No cost figure is given here, because none was measured.

## What it creates

The full list is in `docs/evidence/phase11/terraform-plan.txt` (64 resources). That file predates the Free Plan changes (the NAT gateway and its address are gone by default, an S3
gateway endpoint is added) and has not been regenerated.

| Plan item | Resources |
|---|---|
| 11.3 | VPC with 2 public and 2 private subnets (a NAT gateway only with `enable_nat = true`), an ALB (HTTP, or HTTPS with `certificate_arn`), an ECS Fargate cluster, and a service with `desired_count = 2`. The target group checks `/actuator/health/readiness` on port 9464. |
| 11.4 | RDS PostgreSQL 17 (encrypted, 7-day backups; Flyway creates the `vector` extension). Two ElastiCache Redis 7.1 groups, `budget` and `cache`, with encryption in transit and at rest and auth tokens. |
| 11.5 | Secrets Manager: the RDS-managed master password (Terraform never sees it), the Redis URLs, the cache key, and an empty OpenAI secret. An execution role reads only those secrets. A task role may call `bedrock:InvokeModel` on one model and nothing else. |
| 11.6 | An ADOT sidecar that scrapes the gateway's Prometheus metrics and writes them to CloudWatch as EMF. Four alarms: budget denials, provider error ratio, reconcile stale, outbox lag. They notify an SNS topic, with an optional email subscription. |
| 11.10 | GitHub OIDC provider and a read-only plan role that trusts only `repo:<owner>/<repo>:ref:refs/heads/main`. |

**Not included, by decision:** Kafka (MSK) and the aggregator. The outbox relay is off, so outbox rows wait in Postgres,
as the Phase 8 design allows. The console and the OTel trace export are also not included.

## Before the first apply (owner, once)

1. Enable model access to **Amazon Nova Micro** (or the model you set in `bedrock_model_id`) in the Bedrock console for the region.
2. Create the state bucket: private, versioned, encrypted.
3. Publish the image: run the `image` workflow with `publish = true`, then note the digest it prints.
4. Write `owner.auto.tfvars`, which is git-ignored by the `*.auto.tfvars` rule. Set `gateway_image` to the digest,
   plus `jwt_issuer`, `jwt_jwk_set_uri`, `allowed_cidrs` (your address /32), `alarm_email` and `github_repository`.

```bash
cd infra/terraform
terraform init -backend-config="bucket=<state-bucket>" -backend-config="key=ai-gateway/reference.tfstate" \
  -backend-config="region=ap-southeast-2" -backend-config="encrypt=true" -backend-config="use_lockfile=true"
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
