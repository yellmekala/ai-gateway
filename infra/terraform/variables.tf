variable "region" {
  description = "AWS region (default Sydney). Bedrock model access for the chosen Nova model must be enabled in it."
  type        = string
  default     = "ap-southeast-2"
}

variable "name" {
  description = "Prefix for every resource name."
  type        = string
  default     = "ai-gateway"
}

variable "offline_plan" {
  description = "CI only: plan without an account or credentials. Never true for apply."
  type        = bool
  default     = false
}

variable "account_id" {
  description = "The AWS account id. Passed in rather than looked up, so an offline plan needs no API call."
  type        = string
  default     = "000000000000"
}

variable "gateway_image" {
  description = "Gateway image by digest, from the image workflow (ghcr.io/<owner>/ai-gateway@sha256:...)."
  type        = string
}

variable "desired_count" {
  description = "Gateway tasks. Two shows the gateway is stateless behind a balancer; it is not a capacity figure."
  type        = number
  default     = 2
}

variable "allowed_cidrs" {
  description = "Who may reach the load balancer. Default: nobody. Set your own address for a recorded run."
  type        = list(string)
  default     = []
}

variable "certificate_arn" {
  description = "ACM certificate for HTTPS. Empty: HTTP only, acceptable for a short recorded run from allowed_cidrs."
  type        = string
  default     = ""
}

variable "jwt_issuer" {
  description = "Issuer the gateway accepts tokens from."
  type        = string
}

variable "jwt_jwk_set_uri" {
  description = "JWK set of that issuer. Keys rotate there; nothing is copied into the deployment."
  type        = string
}

variable "jwt_audience" {
  description = "Audience the gateway requires."
  type        = string
  default     = "ai-gateway"
}

variable "routing_models" {
  description = "Catalogue model keys, first eligible wins. bedrock-nova-micro uses the task role, no key. Its catalogue row names the plain model id, so an apac profile needs a catalogue row of its own (see README.md)."
  type        = string
  default     = "bedrock-nova-micro"
}

variable "bedrock_model_id" {
  description = "The one Bedrock model the task role may invoke: a plain model id (amazon.nova-micro-v1:0) or a cross-region inference profile id with a geography prefix (apac.amazon.nova-micro-v1:0, apac.amazon.nova-lite-v1:0). Sydney has no on-demand Nova, so the default is the apac profile."
  type        = string
  default     = "apac.amazon.nova-micro-v1:0"

  validation {
    condition     = can(regex("^([a-z]+[.])?[a-z0-9-]+[.][a-z0-9-]+(-v[0-9]+)?(:[0-9]+)?$", var.bedrock_model_id))
    error_message = "bedrock_model_id must be one model id or inference profile id, never a wildcard."
  }
}

variable "bedrock_foundation_regions" {
  description = "Regions whose foundation-model ARN the task may invoke for the base model of an inference profile. A profile can route to several regions. The default is the APAC profile destinations; verify them in the Bedrock console and narrow this. Ignored for a plain model id."
  type        = list(string)
  default     = ["ap-northeast-1", "ap-northeast-2", "ap-northeast-3", "ap-south-1", "ap-southeast-1", "ap-southeast-2"]
}

variable "enable_nat" {
  description = "Create a NAT gateway and run the tasks in private subnets. Default false: the AWS Free Plan blocks NAT gateways, so the tasks run in public subnets with a public address (inbound still closed). Set true on a paid account."
  type        = bool
  default     = false
}

variable "cpu_architecture" {
  description = "Fargate CPU architecture. The gateway image must be built for the same one (a multi-arch image covers both)."
  type        = string
  default     = "ARM64"

  validation {
    condition     = contains(["ARM64", "X86_64"], var.cpu_architecture)
    error_message = "cpu_architecture must be ARM64 or X86_64."
  }
}

variable "alb_idle_timeout" {
  description = "Load balancer idle timeout in seconds. Long, because a streamed completion can be quiet between events."
  type        = number
  default     = 300
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.micro"
}

variable "redis_node_type" {
  type    = string
  default = "cache.t4g.micro"
}

variable "deletion_protection" {
  description = "Off for the deploy-record-destroy run (11.11). Turn on for anything kept."
  type        = bool
  default     = false
}

variable "alarm_email" {
  description = "Subscribed to the alarm topic. Empty: no subscription (alarms still evaluate and are visible)."
  type        = string
  default     = ""
}

variable "budget_cost_ceiling_usd" {
  description = "Default per-tenant cost ceiling (USD) passed to the gateway. Small on purpose for a demo."
  type        = string
  default     = "0.20"
}

variable "rate_limit_rps" {
  type    = string
  default = "2"
}

variable "rate_limit_burst" {
  type    = string
  default = "5"
}

variable "console_origins" {
  description = "Allowed browser origins for the console (GATEWAY_CONSOLE_ORIGINS). Empty: none."
  type        = string
  default     = ""
}

variable "github_repository" {
  description = "owner/repo allowed to assume the CI plan role through OIDC."
  type        = string
  default     = ""
}
