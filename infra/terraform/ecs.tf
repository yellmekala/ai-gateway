# Plan 11.3: ECS Fargate behind an application load balancer, desired count 2.
#
# Two roles, kept apart:
# - execution role: what ECS needs to start the task (pull the image, read the task's secrets, write logs);
# - task role: what the gateway itself may do. One permission: invoke the one named Bedrock model or inference profile.
#   No other AWS API, so a compromised task can call one model and nothing else.
#
# The outbox relay is off here (GATEWAY_OUTBOX_RELAY_ENABLED=false): this deployment has no Kafka, and with the relay
# off the gateway still serves while outbox rows wait in Postgres (Phase 8 design). The aggregator image exists; MSK is
# not part of the reference deployment (cost), recorded in README.md.

resource "aws_ecs_cluster" "main" {
  name = var.name
  setting {
    name  = "containerInsights"
    value = "enabled"
  }
}

resource "aws_cloudwatch_log_group" "gateway" {
  name              = "/ecs/${var.name}/gateway"
  retention_in_days = 1 # demo: destroyed after the recorded run
}

data "aws_iam_policy_document" "ecs_tasks_assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "execution" {
  name               = "${var.name}-execution"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

resource "aws_iam_role_policy_attachment" "execution_managed" {
  role       = aws_iam_role.execution.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

data "aws_iam_policy_document" "execution_secrets" {
  statement {
    actions = ["secretsmanager:GetSecretValue"]
    resources = concat(
      [for s in aws_secretsmanager_secret.redis_url : s.arn],
      [aws_secretsmanager_secret.cache_key.arn, aws_secretsmanager_secret.openai_key.arn,
      aws_db_instance.main.master_user_secret[0].secret_arn]
    )
  }
}

resource "aws_iam_role_policy" "execution_secrets" {
  name   = "read-task-secrets"
  role   = aws_iam_role.execution.id
  policy = data.aws_iam_policy_document.execution_secrets.json
}

resource "aws_iam_role" "task" {
  name               = "${var.name}-task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

# A cross-region inference profile id starts with a geography prefix (for example apac.amazon.nova-micro-v1:0). Calling
# it needs the profile ARN in this account and region, plus the foundation-model ARN of the base model in every region
# the profile may route to (var.bedrock_foundation_regions). A plain model id needs only the foundation-model ARN.
locals {
  bedrock_is_profile = can(regex("^(apac|us|eu|global)[.]", var.bedrock_model_id))
  bedrock_base_id    = local.bedrock_is_profile ? replace(var.bedrock_model_id, "/^[a-z]+[.]/", "") : var.bedrock_model_id
  bedrock_regions    = local.bedrock_is_profile ? var.bedrock_foundation_regions : [var.region]
  bedrock_resources = concat(
    [for r in local.bedrock_regions : "arn:aws:bedrock:${r}::foundation-model/${local.bedrock_base_id}"],
    local.bedrock_is_profile ? ["arn:aws:bedrock:${var.region}:${var.account_id}:inference-profile/${var.bedrock_model_id}"] : []
  )
}

data "aws_iam_policy_document" "task_bedrock" {
  statement {
    actions   = ["bedrock:InvokeModel"]
    resources = local.bedrock_resources
  }
}

resource "aws_iam_role_policy" "task_bedrock" {
  name   = "invoke-one-model"
  role   = aws_iam_role.task.id
  policy = data.aws_iam_policy_document.task_bedrock.json
}

locals {
  db_secret = aws_db_instance.main.master_user_secret[0].secret_arn

  gateway_environment = {
    SPRING_PROFILES_ACTIVE       = "bedrock"
    GATEWAY_ROUTING_MODELS       = var.routing_models
    GATEWAY_BEDROCK_REGION       = var.region
    GATEWAY_EGRESS_ALLOWED_HOSTS = "bedrock-runtime.${var.region}.amazonaws.com,api.openai.com"
    GATEWAY_DB_URL               = "jdbc:postgresql://${aws_db_instance.main.endpoint}/gateway?sslmode=require"
    GATEWAY_DB_USER              = "gateway"
    GATEWAY_JWT_ISSUER           = var.jwt_issuer
    GATEWAY_JWT_JWK_SET_URI      = var.jwt_jwk_set_uri
    GATEWAY_JWT_AUDIENCE         = var.jwt_audience
    GATEWAY_OUTBOX_RELAY_ENABLED = "false"
    MANAGEMENT_SERVER_PORT       = "9464"
    GATEWAY_TRACE_SAMPLING       = "0.1"

    SERVER_FORWARD_HEADERS_STRATEGY         = "framework" # behind the ALB: honour X-Forwarded-*
    GATEWAY_BUDGET_DEFAULT_COST_CEILING_USD = var.budget_cost_ceiling_usd
    GATEWAY_RATE_LIMIT_RPS                  = var.rate_limit_rps
    GATEWAY_RATE_LIMIT_BURST                = var.rate_limit_burst
    GATEWAY_CONSOLE_ORIGINS                 = var.console_origins
  }

  gateway_secrets = {
    GATEWAY_DB_PASSWORD      = "${local.db_secret}:password::"
    GATEWAY_REDIS_BUDGET_URL = aws_secretsmanager_secret.redis_url["budget"].arn
    GATEWAY_REDIS_CACHE_URL  = aws_secretsmanager_secret.redis_url["cache"].arn
    GATEWAY_CACHE_KEY        = aws_secretsmanager_secret.cache_key.arn
  }
}

resource "aws_ecs_task_definition" "gateway" {
  family                   = "${var.name}-gateway"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 1024
  memory                   = 2048
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = var.cpu_architecture # the gateway image must be built for the same architecture
  }

  container_definitions = jsonencode([
    {
      name                   = "gateway"
      image                  = var.gateway_image
      essential              = true
      stopTimeout            = 60 # above spring.lifecycle.timeout-per-shutdown-phase (45s): in-flight calls drain
      portMappings           = [{ containerPort = 8080 }, { containerPort = 9464 }]
      environment            = [for k, v in local.gateway_environment : { name = k, value = v }]
      secrets                = [for k, v in local.gateway_secrets : { name = k, valueFrom = v }]
      readonlyRootFilesystem = true
      mountPoints            = [{ sourceVolume = "tmp", containerPath = "/tmp" }]
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.gateway.name
          awslogs-region        = var.region
          awslogs-stream-prefix = "gateway"
        }
      }
    },
    {
      # Plan 11.6: scrapes the gateway's Prometheus endpoint on localhost and writes the four alarm metrics to
      # CloudWatch as embedded metric format. Only the declared metrics and dimensions leave the task.
      name        = "metrics"
      image       = "public.ecr.aws/aws-observability/aws-otel-collector:latest" # multi-arch: runs on ARM64 and X86_64
      essential   = false
      environment = [{ name = "AOT_CONFIG_CONTENT", value = local.adot_config }]
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.gateway.name
          awslogs-region        = var.region
          awslogs-stream-prefix = "metrics"
        }
      }
    }
  ])

  volume {
    name = "tmp"
  }
}

resource "aws_lb" "main" {
  name                       = var.name
  load_balancer_type         = "application"
  internal                   = false
  security_groups            = [aws_security_group.alb.id]
  subnets                    = aws_subnet.public[*].id
  idle_timeout               = var.alb_idle_timeout
  drop_invalid_header_fields = true
}

resource "aws_lb_target_group" "gateway" {
  name        = "${var.name}-gw"
  port        = 8080
  protocol    = "HTTP"
  vpc_id      = aws_vpc.main.id
  target_type = "ip"
  # Long enough for an in-flight call to finish after a task is told to stop.
  deregistration_delay = 60

  # Readiness, not liveness: a task whose budget store is down must leave rotation (ADR-14), not be restarted.
  health_check {
    path                = "/actuator/health/readiness"
    port                = "9464"
    matcher             = "200"
    interval            = 10
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_listener" "http" {
  count             = var.certificate_arn == "" ? 1 : 0
  load_balancer_arn = aws_lb.main.arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.gateway.arn
  }
}

resource "aws_lb_listener" "https" {
  count             = var.certificate_arn == "" ? 0 : 1
  load_balancer_arn = aws_lb.main.arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = var.certificate_arn
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.gateway.arn
  }
}

resource "aws_ecs_service" "gateway" {
  name            = "gateway"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.gateway.arn
  desired_count   = var.desired_count
  launch_type     = "FARGATE"
  # Flyway runs at start; give the first start time before the balancer's verdict counts.
  health_check_grace_period_seconds = 120

  network_configuration {
    # No NAT (Free Plan): public subnets and a public address, inbound still closed by the task security group.
    # With a NAT: private subnets and no public address.
    subnets          = var.enable_nat ? aws_subnet.private[*].id : aws_subnet.public[*].id
    security_groups  = [aws_security_group.tasks.id]
    assign_public_ip = !var.enable_nat
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.gateway.arn
    container_name   = "gateway"
    container_port   = 8080
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  depends_on = [aws_lb_listener.http, aws_lb_listener.https]
}
