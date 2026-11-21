// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.dlq;

import com.explore.aigateway.aggregator.support.AbstractAggregatorIT;
import com.explore.aigateway.aggregator.support.Events;
import com.explore.aigateway.aggregator.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DlqIT extends AbstractAggregatorIT {

    private static final String OPERATOR = TestTokens.token("platform", "operator-1", List.of("PLATFORM_OPERATOR"));
    private static final String ADMIN = TestTokens.token("platform", "admin-2", List.of("PLATFORM_ADMIN"));
    private static final String OPERATOR_AND_ADMIN = TestTokens.token("platform", "operator-1",
            List.of("PLATFORM_OPERATOR", "PLATFORM_ADMIN"));

    private JsonNode poisonEntry(String tenant, String garbage) {
        publish(CALLS_TOPIC, tenant, garbage.getBytes(StandardCharsets.UTF_8));
        await("dead letter recorded for " + tenant, Duration.ofSeconds(30), () -> jdbc
                .sql("SELECT count(*) FROM usage_agg.dead_letter WHERE tenant_id = :t").param("t", tenant)
                .query(Long.class).single() == 1);
        String id = jdbc.sql("SELECT id FROM usage_agg.dead_letter WHERE tenant_id = :t").param("t", tenant)
                .query(String.class).single();
        return get("/api/v1/admin/dlq/" + id, OPERATOR).body();
    }

    @Test
    void aPoisonRecordIsParkedWithHeadersAndTheStreamKeepsMoving() {
        String tenant = "tenant-poison-" + UUID.randomUUID().toString().substring(0, 6);
        JsonNode entry = poisonEntry(tenant, "this is not json");
        assertThat(entry.get("reasonCode").asText()).isEqualTo("NOT_JSON");
        assertThat(entry.get("status").asText()).isEqualTo("PENDING");

        // The record is on the DLQ topic untouched, with the failure in headers.
        var onDlq = readAll(DLQ_TOPIC).stream().filter(r -> tenant.equals(r.key())).toList();
        assertThat(onDlq).hasSize(1);
        assertThat(new String(onDlq.get(0).value(), StandardCharsets.UTF_8)).isEqualTo("this is not json");
        assertThat(header(onDlq.get(0), "dlq.reason")).isEqualTo("NOT_JSON");
        assertThat(header(onDlq.get(0), "dlq.sourceTopic")).isEqualTo(CALLS_TOPIC);

        // The table holds workflow state and position, never the record.
        assertThat(entry.toString()).doesNotContain("this is not json");

        // A good event after the poison one is still applied: one bad record does not block the partition.
        publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), Instant.now(), "OK", "0")));
        await("good event applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 1);
    }

    @Test
    void replayNeedsADifferentPersonToApprove() {
        String tenant = "tenant-replay-" + UUID.randomUUID().toString().substring(0, 6);
        String id = poisonEntry(tenant, "{\"half\":").get("id").asText();

        var asked = post("/api/v1/admin/dlq/" + id + "/request-replay", OPERATOR, Map.of("ticket", "INC-1042"));
        assertThat(asked.status()).isEqualTo(200);
        assertThat(asked.body().get("status").asText()).isEqualTo("REPLAY_REQUESTED");
        assertThat(asked.body().get("requestedBy").asText()).isEqualTo("operator-1");

        // The requester cannot approve, even holding the admin role as well.
        var self = post("/api/v1/admin/dlq/" + id + "/approve", OPERATOR_AND_ADMIN, null);
        assertThat(self.status()).isEqualTo(403);
        assertThat(self.body().get("code").asText()).isEqualTo("DLQ_SELF_APPROVAL");
        // An operator without the admin role is stopped at the door.
        assertThat(post("/api/v1/admin/dlq/" + id + "/approve", OPERATOR, null).status()).isEqualTo(403);
        assertThat(get("/api/v1/admin/dlq/" + id, OPERATOR).body().get("status").asText())
                .isEqualTo("REPLAY_REQUESTED");

        long before = readAll(CALLS_TOPIC).stream().filter(r -> header(r, "replayOf") != null).count();
        var approved = post("/api/v1/admin/dlq/" + id + "/approve", ADMIN, null);
        assertThat(approved.status()).isEqualTo(200);
        assertThat(approved.body().get("status").asText()).isEqualTo("REPLAYED");
        assertThat(approved.body().get("decidedBy").asText()).isEqualTo("admin-2");

        // The record went back to the source topic carrying the dead letter's id.
        var replays = readAll(CALLS_TOPIC).stream().filter(r -> id.equals(header(r, "replayOf"))).toList();
        assertThat(replays).hasSize(1);
        assertThat(before + 1).isEqualTo(readAll(CALLS_TOPIC).stream().filter(r -> header(r, "replayOf") != null).count());

        // Both steps are audited with who did them.
        List<Map<String, Object>> audit = jdbc.sql("""
                SELECT actor, action FROM usage_agg.dead_letter_audit WHERE dead_letter_id = CAST(:id AS uuid)
                 ORDER BY at""").param("id", id).query().listOfRows();
        assertThat(audit).extracting(r -> r.get("action")).contains("ENTERED", "REPLAY_REQUESTED", "REPLAYED");
        assertThat(audit).filteredOn(r -> "REPLAYED".equals(r.get("action")))
                .extracting(r -> r.get("actor")).containsExactly("admin-2");

        // It is not replayable twice.
        assertThat(post("/api/v1/admin/dlq/" + id + "/approve", ADMIN, null).status()).isEqualTo(409);
    }

    @Test
    void discardNeedsAReasonCodeATicketAndASecondPerson() {
        String tenant = "tenant-discard-" + UUID.randomUUID().toString().substring(0, 6);
        String id = poisonEntry(tenant, "garbage-for-discard").get("id").asText();
        String path = "/api/v1/admin/dlq/" + id;

        // Free text is not accepted as a reason, and the ticket is a short identifier, not a sentence.
        assertThat(post(path + "/request-discard", OPERATOR, Map.of("reason", "it contained a customer name",
                "ticket", "INC-7")).status()).isEqualTo(400);
        assertThat(post(path + "/request-discard", OPERATOR, Map.of("reason", "TEST_DATA",
                "ticket", "has spaces and is long")).status()).isEqualTo(400);

        var asked = post(path + "/request-discard", OPERATOR, Map.of("reason", "TEST_DATA", "ticket", "INC-7"));
        assertThat(asked.status()).isEqualTo(200);
        assertThat(asked.body().get("status").asText()).isEqualTo("DISCARD_REQUESTED");
        assertThat(post(path + "/approve", OPERATOR_AND_ADMIN, null).status()).isEqualTo(403);

        var done = post(path + "/approve", ADMIN, null);
        assertThat(done.body().get("status").asText()).isEqualTo("DISCARDED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM usage_agg.dead_letter_audit
                 WHERE dead_letter_id = CAST(:id AS uuid) AND action IN ('DISCARD_REQUESTED','DISCARDED')""")
                .param("id", id).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void rejectingReturnsTheEntryToPendingWithNothingDone() {
        String tenant = "tenant-reject-" + UUID.randomUUID().toString().substring(0, 6);
        String id = poisonEntry(tenant, "garbage-for-reject").get("id").asText();
        post("/api/v1/admin/dlq/" + id + "/request-replay", OPERATOR, Map.of("ticket", "INC-9"));
        var rejected = post("/api/v1/admin/dlq/" + id + "/reject", ADMIN, null);
        assertThat(rejected.status()).isEqualTo(200);
        assertThat(rejected.body().get("status").asText()).isEqualTo("PENDING");
        assertThat(readAll(CALLS_TOPIC).stream().filter(r -> id.equals(header(r, "replayOf")))).isEmpty();
    }

    @Test
    void anActionOnTheWrongStateOrAnUnknownEntryIsRefusedWithAStableCode() {
        String tenant = "tenant-state-" + UUID.randomUUID().toString().substring(0, 6);
        String id = poisonEntry(tenant, "garbage-for-state").get("id").asText();
        var pending = post("/api/v1/admin/dlq/" + id + "/approve", ADMIN, null);
        assertThat(pending.status()).isEqualTo(409);
        assertThat(pending.body().get("code").asText()).isEqualTo("DLQ_WRONG_STATE");
        var missing = get("/api/v1/admin/dlq/" + UUID.randomUUID(), OPERATOR);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().get("code").asText()).isEqualTo("DLQ_NOT_FOUND");
        assertThat(get("/api/v1/admin/dlq", TestTokens.consumer("t")).status()).isEqualTo(403);
        assertThat(get("/api/v1/admin/dlq", null).status()).isEqualTo(401);
    }

    @Test
    void anEventsOwnProcessingFailureIsRetriedWithinABudgetThenDeadLettered() {
        // 18 integer digits passes the parser but not NUMERIC(24,8): a failure that belongs to this event.
        String tenant = "tenant-overflow-" + UUID.randomUUID().toString().substring(0, 6);
        publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), Instant.now(), "OK",
                "999999999999999999.00000000")));
        await("dead-lettered after the budget", Duration.ofSeconds(30), () -> jdbc
                .sql("SELECT count(*) FROM usage_agg.dead_letter WHERE tenant_id = :t").param("t", tenant)
                .query(Long.class).single() == 1);
        Map<String, Object> row = jdbc.sql("SELECT reason_code, attempts FROM usage_agg.dead_letter WHERE tenant_id = :t")
                .param("t", tenant).query().singleRow();
        assertThat(row.get("reason_code")).isEqualTo("PROCESSING_FAILED:DataIntegrityViolationException");
        assertThat(((Number) row.get("attempts")).intValue()).isEqualTo(3);
        assertThat(processedCount(tenant)).isZero();                 // the failed transaction left no trace
        assertThat(((Number) rollupTotals(tenant).get("calls")).longValue()).isZero();
    }
}
