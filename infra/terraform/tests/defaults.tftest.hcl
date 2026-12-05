mock_provider "aws" {
  # Mocked data sources return random strings; IAM policy attributes must be valid JSON.
  mock_data "aws_iam_policy_document" {
    defaults = {
      json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}"
    }
  }
}
mock_provider "random" {}

variables {
  offline_plan    = true
  gateway_image   = "ghcr.io/example/ai-gateway@sha256:0000000000000000000000000000000000000000000000000000000000000000"
  jwt_issuer      = "https://issuer.example.invalid"
  jwt_jwk_set_uri = "https://issuer.example.invalid/.well-known/jwks.json"
}

run "free_plan_defaults" {
  command = plan

  assert {
    condition     = length(aws_nat_gateway.main) == 0
    error_message = "no NAT gateway by default"
  }
  assert {
    condition     = var.region == "ap-southeast-2"
    error_message = "region must be Sydney"
  }
  assert {
    condition     = aws_ecs_task_definition.gateway.runtime_platform[0].cpu_architecture == "ARM64"
    error_message = "ARM64 expected"
  }
  assert {
    condition     = aws_db_instance.main.engine_version == "17"
    error_message = "Postgres 17 expected"
  }
  assert {
    condition     = aws_lb.main.idle_timeout == 300
    error_message = "ALB idle timeout 300"
  }
  assert {
    condition     = aws_ecs_service.gateway.network_configuration[0].assign_public_ip == true
    error_message = "tasks need a public IP without NAT"
  }
}
