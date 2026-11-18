#!/usr/bin/env bash
# D1.2.3: add the console client, the gateway roles and three synthetic users to a running platform Keycloak realm.
# Applies deploy/keycloak/gateway-console-partial-import.json through the admin REST API (existing items are
# skipped), then sets each user's password from the environment. Nothing secret is stored in the repo.
#
# Needs: curl, jq, a Keycloak with realm "platform" (the platform repo's compose/spikes/keycloak.yaml).
#   KC_URL                     default http://localhost:8190
#   KC_ADMIN_USER              default admin
#   KC_ADMIN_PASSWORD          required (the platform .env value)
#   KC_CONSOLE_USER_PASSWORD   required; set for all three synthetic users
#
# Then start the console with:
#   VITE_OIDC_ISSUER=http://localhost:8190/realms/platform VITE_OIDC_CLIENT_ID=gateway-console npm run dev
# and the gateway with GATEWAY_JWT_ISSUER=http://localhost:8190/realms/platform and
# GATEWAY_JWT_JWK_SET_URI=http://localhost:8190/realms/platform/protocol/openid-connect/certs.
set -euo pipefail

url="${KC_URL:-http://localhost:8190}"
: "${KC_ADMIN_PASSWORD:?set KC_ADMIN_PASSWORD}"
: "${KC_CONSOLE_USER_PASSWORD:?set KC_CONSOLE_USER_PASSWORD}"
file="$(dirname "$0")/../deploy/keycloak/gateway-console-partial-import.json"

admin_token="$(curl -sf "$url/realms/master/protocol/openid-connect/token" \
  --data-urlencode grant_type=password --data-urlencode client_id=admin-cli \
  --data-urlencode "username=${KC_ADMIN_USER:-admin}" --data-urlencode "password=$KC_ADMIN_PASSWORD" | jq -r .access_token)"
auth=(-H "Authorization: Bearer $admin_token" -H "Content-Type: application/json")

curl -sf "${auth[@]}" -X POST "$url/admin/realms/platform/partialImport" --data-binary "@$file" \
  | jq '{added, skipped, overwritten}'

for user in console-auditor-a console-reviewer-a console-operator-a; do
  id="$(curl -sf "${auth[@]}" "$url/admin/realms/platform/users?exact=true&username=$user" | jq -r '.[0].id')"
  jq -n --arg v "$KC_CONSOLE_USER_PASSWORD" '{type: "password", temporary: false, value: $v}' \
    | curl -sf "${auth[@]}" -X PUT "$url/admin/realms/platform/users/$id/reset-password" --data-binary @-
  echo "password set for $user"
done
