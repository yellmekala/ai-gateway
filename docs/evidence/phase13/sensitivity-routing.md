# Plan 13.2 data-sensitivity routing, real capture 2026-11-13

Packaged jar on :8081, throwaway pgvector Postgres and two Redis, stub provider, no key. Routing list `stub-echo,stub-echo-b,stub-private`
(`stub-echo*` cleared to INTERNAL, `stub-private` to RESTRICTED). The card number is a synthetic test number. Response text elided by the script.
Call 4 makes `stub-private` fail before sending (`[[stub:fail=NOT_SENT:stub-private]]`): the gateway refuses with 422 rather than try a public model.

```
$ POST /api/v1/chat  key=sens-0001  content: Summarise the dispute for the customer
{"invocationId":"f866d0aa-a52d-4a91-90be-ef9b029210d0","correlationId":"4c21f2b9-3189-4a92-903b-5c48648353f4","status":"OK","output":"Stub response for a summary request with 1 message(s).","usage":{"inputTokens":6,"outputTokens":9,"source"
  HTTP 200
$ POST /api/v1/chat  key=sens-0002  content: Summarise the dispute on card 4111 1111 1111 1111 for the customer
{"invocationId":"d03dcf9b-ba34-496d-9791-6c3c8eb03300","correlationId":"0e153ebc-6ce9-42f5-aff6-27e87d037cd6","status":"OK","output":"Stub response for a summary request with 1 message(s).","usage":{"inputTokens":9,"outputTokens":9,"source"
  HTTP 200
$ POST /api/v1/chat  key=sens-0003  content: Summarise the dispute and reply to jane.doe@example.com
{"invocationId":"eb93aea7-6799-4b16-9894-bdf24e7dd6ea","correlationId":"153cb967-85a3-46bc-986b-9dc4e98a7151","status":"OK","output":"Stub response for a summary request with 1 message(s).","usage":{"inputTokens":7,"outputTokens":9,"source"
  HTTP 200
$ POST /api/v1/chat  key=sens-0004  content: [[stub:fail=NOT_SENT:stub-private]] Summarise the dispute on card 4111 1111 1111 1111 for the customer
{"code":"SENSITIVITY_BLOCKED","message":"No available model is cleared for the sensitivity of this request. Nothing was sent to a model that is not cleared for it.","correlationId":"2f75a667-48ed-438a-a04a-4e3ff1b85d2a","invocationId":"746f
  HTTP 422
$ POST /api/v1/chat  key=sens-0004  content: Summarise the dispute on card 4111 1111 1111 1111 for the customer (same key, private model back)
{"invocationId":"25d09f23-c675-4b82-bb59-52bb280cafa9","correlationId":"18c0e0cf-c932-49fa-ab8f-de4c206d7df9","status":"OK","output":"Stub response for a summary request with 1 message(s).","usage":{"inputTokens":14,"outputTokens":9,"source
  HTTP 200
--- ledger (the level only; no detected value anywhere in the row)
 idempotency_key |       status        |  model_key   | data_sensitivity | execution_certainty |                                                 routing_reason                                                 
-----------------+---------------------+--------------+------------------+---------------------+----------------------------------------------------------------------------------------------------------------
 sens-0001       | OK                  | stub-echo    | PUBLIC           | EXECUTED            | first configured model
 sens-0002       | OK                  | stub-private | RESTRICTED       | EXECUTED            | first eligible configured model (stub-echo: not cleared for RESTRICTED data (declares INTERNAL); stub-echo-b: 
 sens-0003       | OK                  | stub-echo    | INTERNAL         | EXECUTED            | first configured model
 sens-0004       | SENSITIVITY_BLOCKED | stub-private | RESTRICTED       | NOT_EXECUTED        | no cleared model could send: connection failed: stub: connection refused
 sens-0004       | OK                  | stub-private | RESTRICTED       | EXECUTED            | first eligible configured model (stub-echo: not cleared for RESTRICTED data (declares INTERNAL); stub-echo-b: 
(5 rows)

--- any 4111 in the ledger or outbox for this tenant?
0
0
--- outbox payload level for the RESTRICTED call
OK|stub-echo|PUBLIC
OK|stub-private|RESTRICTED
OK|stub-echo|INTERNAL
SENSITIVITY_BLOCKED|stub-private|RESTRICTED
OK|stub-private|RESTRICTED
--- :9481/actuator/prometheus, invocation counter by sensitivity
      1 model="stub-echo",provider="STUB",sensitivity="INTERNAL"
      1 model="stub-echo",provider="STUB",sensitivity="PUBLIC"
      2 model="stub-private",provider="STUB",sensitivity="RESTRICTED"
gateway_invocations_total{model="stub-echo",provider="STUB",sensitivity="INTERNAL",status="OK",task_class="SUMMARY"} 1.0
gateway_invocations_total{model="stub-echo",provider="STUB",sensitivity="PUBLIC",status="OK",task_class="SUMMARY"} 1.0
gateway_invocations_total{model="stub-private",provider="STUB",sensitivity="RESTRICTED",status="OK",task_class="SUMMARY"} 2.0
gateway_invocations_total{model="stub-private",provider="STUB",sensitivity="RESTRICTED",status="SENSITIVITY_BLOCKED",task_class="SUMMARY"} 1.0
done
```
