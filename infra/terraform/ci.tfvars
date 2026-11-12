# Values for the offline plan in CI: placeholders only, nothing real. Not used for apply.
offline_plan      = true
gateway_image     = "ghcr.io/example/ai-gateway@sha256:0000000000000000000000000000000000000000000000000000000000000000"
jwt_issuer        = "https://issuer.example.invalid"
jwt_jwk_set_uri   = "https://issuer.example.invalid/.well-known/jwks.json"
allowed_cidrs     = ["203.0.113.10/32"]
github_repository = "example/ai-gateway"
