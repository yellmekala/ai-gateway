variable "region" {
  description = "AWS region. Bedrock model access for Amazon Nova Micro must be enabled in it."
  type        = string
  default     = "us-east-1"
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
  description = "Catalogue model keys, first eligible wins. bedrock-nova-micro uses the task role, no key."
  type        = string
  default     = "bedrock-nova-micro"
}

variable "bedrock_model_id" {
  description = "The one Bedrock model the task role may invoke."
  type        = string
  default     = "amazon.nova-micro-v1:0"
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

variable "github_repository" {
  description = "owner/repo allowed to assume the CI plan role through OIDC."
  type        = string
  default     = ""
}
