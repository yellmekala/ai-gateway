# Service tokens from a shared realm (platform spike S-3)

What a token issued by a new shared identity realm must carry, and how the gateway must be configured, for a call to be
accepted and its usage attributed to the right tenant. Read from code on 2026-11-15; test added in this increment.
No identity provider runs in this repository; the cross-repo spike against a real realm runs from the platform repo.

## Gateway configuration (`gateway-api/src/main/resources/application.yml:38-42`, `SecurityConfig.java:135-170`)

| Property | Env var | Meaning |
|---|---|---|
| `gateway.security.issuer` | `GATEWAY_JWT_ISSUER` | Must equal the token's `iss` exactly (string compare, `JwtIssuerValidator`). For a realm: `https://<host>/realms/<realm>` |
| `gateway.security.audience` | `GATEWAY_JWT_AUDIENCE` | Default `ai-gateway`. The token's `aud` must **contain** this value |
| `gateway.security.jwk-set-uri` | `GATEWAY_JWT_JWK_SET_URI` | The realm's key-set URL (`.../protocol/openid-connect/certs`). Keys are fetched and cached by the decoder; a token's `kid` selects the key |
| `gateway.security.public-key-location` | `GATEWAY_JWT_PUBLIC_KEY_LOCATION` | A fixed PEM public key. **Exactly one** of this and `jwk-set-uri` must be set; both or neither fails startup |
| `gateway.security.clock-skew` | (none) | 30 s, applied to `exp` and `nbf` |

Algorithm: RS256 only (`SecurityConfig.java:161,166`). A realm that signs with RS512 or ES256 is rejected. Set the realm's
default signature algorithm to RS256 for this client.

## Token claims the gateway reads

| Claim | Required | Used for | Source |
|---|---|---|---|
| `iss` | yes | equality with the configured issuer | `SecurityConfig.java:146` |
| `aud` | yes | must contain the configured audience; list or single string both work | `SecurityConfig.java:139` |
| `exp`, `nbf` | validated if present | expiry with 30 s skew. **A token with no `exp` is accepted** (probed locally; `JwtTimestampValidator` only checks claims that exist) | `SecurityConfig.java:145` |
| `tenant_id` | yes | the tenant for every read, write, budget and cache key; written to `invocation_ledger.tenant_id` | `TenantContextFactory.java:22,34`; `SecurityConfig.java:141` |
| `sub` | yes in practice | written to `invocation_ledger.subject` (`VARCHAR(128) NOT NULL`); `TenantContext` rejects a blank subject | `TenantContextFactory.java:34`; `TenantContext.java` |
| `roles` | yes, **top level** | a JSON array of strings; each becomes `ROLE_<name>`. `/chat` needs `GATEWAY_CONSUMER` | `TenantContextFactory.java:23,43-46`; `SecurityConfig.java:69-71` |

Not read: `azp`, `scope`, `preferred_username`, `realm_access`, `resource_access`, `client_id`. A realm's default role
placement (`realm_access.roles` or `resource_access.<client>.roles`) is **not** read: a token with roles only there is a 403.

## What the realm must do for the `reconcile-ai` service account

1. Register a client `reconcile-ai` with service accounts (client credentials) enabled.
2. Add an audience mapper that puts `ai-gateway` into `aud` (alone or alongside others).
3. Add a hard-coded claim mapper `tenant_id` = the tenant reconcile-ai calls as (one per client; a client serves one tenant).
4. Add a mapper that emits a **top-level** `roles` claim as a JSON array containing `GATEWAY_CONSUMER` (a user-realm-role
   mapper with "Token Claim Name" `roles` and "Multivalued" on, or a hard-coded claim). The realm's own `realm_access` block is ignored.
5. Signature algorithm RS256. Keep the realm's default token lifetime; the gateway sets no upper bound of its own.

How the real realm names these mappers, and whether its default `aud` handling passes, is UNVERIFIED until S-3 runs.

## Test: `gateway-api/src/test/java/com/explore/aigateway/api/security/ServiceTokenIT.java`

A local HTTP server publishes a JWK set; the gateway is started with `jwk-set-uri` pointing at it (an
`ApplicationContextInitializer`, because the base class's dynamic property for the PEM key cannot be overridden).
Tokens are signed with the matching key, with a realm-style issuer, a UUID `sub`, `azp`, `scope`, `preferred_username`
and `realm_access`, plus the claims the gateway reads.

| Case | Asserts |
|---|---|
| `accepted` | 200; ledger `tenant_id` equals the token's `tenant_id`; ledger `subject` equals `sub` |
| `lookupWithServiceToken` | the service can `GET /api/v1/invocations/{id}` its own call (200); another tenant gets 404 |
| `singleStringAudience` | `aud: "ai-gateway"` (a string, as a realm writes one audience) is accepted |
| `audienceMustContainTheGateway` | `aud: ["eka-api"]` → 401 `UNAUTHENTICATED`, no ledger row; `aud: ["eka-api","ai-gateway"]` → 200 |
| `rolesMustBeATopLevelClaim` | roles only under `realm_access.roles` → 403 `FORBIDDEN` |
| `unknownSigningKey` | signed by a key the JWK set does not publish → 401 |

Run: `./mvnw -B -pl gateway-api -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=ServiceTokenIT -Dfailsafe.failIfNoSpecifiedTests=false`
Result 2026-11-15, local, stub provider: 6 tests, 0 failures.

## Open points for the platform

- **No `exp` is accepted.** If the realm ever issues a token without `exp` it would be valid for ever. Realm defaults always set it; a gateway-side "exp required" validator would be a small change (not made here; out of this increment's scope).
- `aud` **contains**, not equals: a token minted for several services is accepted by all of them. Per-service audiences do not isolate callers on their own; the realm's client scopes must.
- One audience for users and services; there is no separate service audience (BRD NFR-01 as corrected in Q0.2).
- Tenant is fixed per client by a mapper. A service that must call as several tenants needs one client per tenant.
