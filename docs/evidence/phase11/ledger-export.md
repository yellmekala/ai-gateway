# Phase 11.12 ledger export, real capture 2026-11-12

New jar on :8081, throwaway pgvector Postgres, two Redis, adobe/s3mock:5.2.3 (stub provider, no key). Three chat calls carried the text `SECRET-PROMPT-MARKER`; the exported object contains it 0 times. s3mock accepts the SSE request but does not encrypt.
```
chat 1 -> 200
chat 2 -> 200
chat 3 -> 200
--- consumer token on the admin endpoint
{"code":"FORBIDDEN","message":"This token does not carry a role allowed to call this endpoint.","timestamp":"2026-11-12T12:20:47.344765500Z"}
HTTP 403
--- operator export
{"tenantId":"tenant-exp-1","key":"tenants/tenant-exp-1/ledger/dt=2026-11-12/20261112T112047Z_20261112T132047Z_d6d03bac-3d2c-4145-a95d-b54cd17a0626.jsonl","rows":3}
HTTP 200
--- unsafe tenant id
<!doctype html> ... Tomcat 400 page (path with an encoded slash is refused by the container before the controller)
HTTP 400
--- list
{"tenantId":"tenant-exp-1","keys":["tenants/tenant-exp-1/ledger/dt=2026-11-12/20261112T112047Z_20261112T132047Z_d6d03bac-3d2c-4145-a95d-b54cd17a0626.jsonl"]}
HTTP 200
--- object tenants/tenant-exp-1/ledger/dt=2026-11-12/20261112T112047Z_20261112T132047Z_d6d03bac-3d2c-4145-a95d-b54cd17a0626.jsonl (first line, fields only)
{"ledgerId":"b8cbd43c-7bc1-40ff-8e1e-8d15b7c13560","tenantId":"tenant-exp-1","correlationId":"e89881d7-2a65-49c9-a3fd-40676c3c46be","createdAt":"2026-11-12T12:20:46.826230Z","taskClass":"SUMMARY","status":"OK","modelKey":"stub-echo","provider":"STUB","isFallback":false,"policyVersion":"p1","inputTokens":2,"outputTokens":9,"cachedInputTokens":0,"usageSource":"PROVIDER_REPORTED","estimatedCostUsd":"0.00000000","actualCostUsd":"0.00000000","pricingVersion":"stub-0","region":"local","gatewayLatencyMs":517,"providerLatencyMs":7,"executionCertainty":"EXECUTED","retentionClass":"STANDARD"}
--- marker present in object? (count)
0
--- audit rows
     action      |  target_type  | actor 
-----------------+---------------+-------
 LEDGER_EXPORTED | ledger_export | ops-1
(1 row)

--- purge
{"tenantId":"tenant-exp-1","objectsRemoved":1}
HTTP 200
done
```
