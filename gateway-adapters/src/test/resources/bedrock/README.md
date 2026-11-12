# Bedrock Converse fixtures

These bodies follow the Converse response shape in the AWS API reference (`Converse`, `TokenUsage`,
`StopReason`, error types). **They were written from the documentation, not recorded from AWS**: no AWS
account was used in Phase 11 (offline first, by decision). When a live run is approved, replace them with
recorded bodies and re-run `BedrockContractIT`; any difference is an ADR-15 entry.

`%TEXT%`, `%IN%`, `%OUT%`, `%CACHED%` are filled in by `FakeBedrockServer`.
