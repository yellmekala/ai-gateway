# Plan 13.1 stream timing, real capture 2026-11-13

Packaged jar on :8081, throwaway pgvector Postgres and two Redis, stub provider, no key. Production defaults (heartbeat 5 s).
Two streams: three chunks with `chunkdelay=400`, and one the client leaves after 300 ms (`chunkdelay=1500`).
These are stub timings that show the meters and the column work. They are not gateway latency figures; none is published (13.3).

```
$ curl -N -X POST :8081/api/v1/chat/stream  (body: [[stub:chunks=3]] [[stub:chunkdelay=400]] summarise)
event:routed
data:{"correlationId":"0487981c-71d6-40b7-aa0c-c798f28b9468","model":"stub-echo"}

event:token
data:{"text":"tok0 "}

event:token
data:{"text":"tok1 "}

event:token
data:{"text":"tok2 "}

event:completed
data:{"invocationId":"fb3f89e0-8ce1-4ea9-9edd-6ff966dbdc1d","correlationId":"0487981c-71d6-40b7-aa0c-c798f28b9468","status":"OK","usage":{"inputTokens":3,"outputTokens":3,"source":"PROVIDER_REPORTED"}}


$ same, client leaves after 300 ms (chunkdelay=1500: before the first token)
event:routed
data:{"correlationId":"a6c7b3c4-5ec5-4ecb-b308-623ace244c66","model":"stub-echo"}

(curl exit 28 : client left)
--- ledger: status, provider_latency_ms (stream duration), first_token_ms
 idempotency_key |     status     | provider_latency_ms | first_token_ms 
-----------------+----------------+---------------------+----------------
 ttft-0001       | OK             |                1251 |            410
 ttft-0002       | PARTIAL_STREAM |                3016 |           1508
(2 rows)

--- :9481/actuator/prometheus, stream meters (count and sum lines)
gateway_stream_duration_seconds_count{model="stub-echo",outcome="OK"} 1
gateway_stream_duration_seconds_sum{model="stub-echo",outcome="OK"} 1.251
gateway_stream_duration_seconds_count{model="stub-echo",outcome="PARTIAL_STREAM"} 1
gateway_stream_duration_seconds_sum{model="stub-echo",outcome="PARTIAL_STREAM"} 3.016
gateway_stream_first_token_seconds_count{model="stub-echo",outcome="OK"} 1
gateway_stream_first_token_seconds_sum{model="stub-echo",outcome="OK"} 0.41
gateway_stream_first_token_seconds_count{model="stub-echo",outcome="PARTIAL_STREAM"} 1
gateway_stream_first_token_seconds_sum{model="stub-echo",outcome="PARTIAL_STREAM"} 1.508
done
```

Reading it:
- `first_token_ms` is 410 for the first stream: provider send to the first content chunk, the stub's 400 ms plus overhead.
- `provider_latency_ms` is 1251: three chunks at 400 ms. The same value is the `gateway_stream_duration` sample.
- The second stream: curl left at 300 ms, but the gateway only notices a gone client when it writes (documented in
  `StreamRunner`). The first chunk arrived at 1508 ms and was accepted by the still-open stream, so the row is
  `PARTIAL_STREAM` with a first-token time. The test `StreamTimingIT` uses a different path (client closed before the
  first token, `UNKNOWN_OUTCOME`, no first-token sample).

## Found by this capture (before the fix)

The first capture of the same request showed `provider_latency_ms` 6242 for a 1.2 s stream, repeatably (6233, 6227). After the last
chunk the writer sat in `poll(heartbeat)` for the whole 5 s heartbeat, because `producerDone` did not wake it: every
stream ended up to one heartbeat late, and that tail was in the duration. The integration tests use a 200 ms heartbeat, which
hid it. `StreamBuffer.producerDone` now wakes the writer (`BackpressureTest.producerDoneWakesTheWaitingWriter`). The same
run logged `Unhandled java.io.IOException` at ERROR when the client left; it is now handled as a gone client (BUGS #46, #47).
