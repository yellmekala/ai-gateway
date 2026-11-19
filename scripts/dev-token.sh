#!/usr/bin/env bash
# Mint a short-lived RS256 JWT for local manual testing. Local development only.
#
# The key pair is generated once into private/dev-jwt/ (git-ignored) and never committed.
# Start the gateway with:
#   GATEWAY_JWT_ISSUER=https://issuer.local.example
#   GATEWAY_JWT_PUBLIC_KEY_LOCATION=file:private/dev-jwt/public.pem
#
# Usage: scripts/dev-token.sh <tenant> [roles-comma-separated] [subject] [azp]
#   scripts/dev-token.sh tenant-a                       -> GATEWAY_CONSUMER
#   scripts/dev-token.sh tenant-a PROMPT_ADMIN,GATEWAY_CONSUMER
#   scripts/dev-token.sh tenant-a GATEWAY_CONSUMER svc-ops ops-agent-gateway   -> with azp (tool allow-list, D1.3.1)
set -euo pipefail

tenant="${1:?tenant required}"
roles="${2:-GATEWAY_CONSUMER}"
subject="${3:-dev-user}"
azp="${4:-}"
dir="private/dev-jwt"

if [[ ! -f "$dir/private.pem" ]]; then
  mkdir -p "$dir"
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$dir/private.pem" 2>/dev/null
  openssl pkey -in "$dir/private.pem" -pubout -out "$dir/public.pem"
fi

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

now=$(date +%s)
roles_json=$(printf '%s' "$roles" | awk -F, '{for(i=1;i<=NF;i++){printf "%s\"%s\"", (i>1?",":""), $i}}')
header='{"alg":"RS256","typ":"JWT"}'
payload=$(printf '{"iss":"https://issuer.local.example","aud":["ai-gateway"],"sub":"%s","tenant_id":"%s","roles":[%s],"iat":%d,"exp":%d}' \
  "$subject" "$tenant" "$roles_json" "$now" "$((now + 3600))")
if [[ -n "$azp" ]]; then
  payload="${payload%\}},\"azp\":\"${azp}\"}"
fi

unsigned="$(printf '%s' "$header" | b64url).$(printf '%s' "$payload" | b64url)"
signature=$(printf '%s' "$unsigned" | openssl dgst -sha256 -sign "$dir/private.pem" -binary | b64url)
printf '%s.%s\n' "$unsigned" "$signature"
