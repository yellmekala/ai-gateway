// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.stream;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.provider.FailureClassification;

import java.util.Objects;

/**
 * What a stream's end means for the ledger and the reservation. Pure, so the table is tested on its own.
 * <p>
 * The reasoning, in one place:
 * <ul>
 *   <li>A stream that completed is {@code OK}; the provider ran it.</li>
 *   <li>A stream cut after at least one chunk arrived is {@code PARTIAL_STREAM} and the provider
 *       <em>ran</em> it: output was generated, so the reservation is settled, never released. A client leaving
 *       does not un-spend what the provider produced. The usage is the provider's if it reported any, else an
 *       estimate labelled as one.</li>
 *   <li>A stream cut before the first chunk is {@code UNKNOWN_OUTCOME}. The request was sent and nothing came
 *       back, which is exactly the state ADR-12 says to hold, not to guess: no tokens, no actual cost, the
 *       reservation held.</li>
 *   <li>A provider failure with no chunk keeps the adapter's classification (it may be NOT_SENT or
 *       RETRYABLE_FAILURE, which release the reservation). With chunks it is {@code PARTIAL_STREAM}.</li>
 * </ul>
 * A stream is never retried and never failed over once it has started, whatever the failure.
 */
public final class StreamSettlement {

    public record Decision(InvocationStatus status, ExecutionCertainty certainty, String reason) {

        public Decision {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(certainty, "certainty");
        }
    }

    private StreamSettlement() {
    }

    public static Decision decide(StreamLifecycle.Terminal terminal, int chunks) {
        Objects.requireNonNull(terminal, "terminal");
        StreamEnd end = terminal.end();
        String reason = "stream " + end.name().toLowerCase() + " after " + chunks + " chunk(s)";
        return switch (end) {
            case COMPLETED -> new Decision(InvocationStatus.OK, ExecutionCertainty.EXECUTED, reason);
            case CLIENT_DISCONNECTED, OVERRUN, DEADLINE -> chunks > 0
                    ? new Decision(InvocationStatus.PARTIAL_STREAM, ExecutionCertainty.EXECUTED, reason)
                    : new Decision(InvocationStatus.UNKNOWN_OUTCOME, ExecutionCertainty.UNKNOWN, reason);
            case PROVIDER_FAILED -> {
                FailureClassification c = terminal.failure();
                yield chunks > 0
                        ? new Decision(InvocationStatus.PARTIAL_STREAM, ExecutionCertainty.EXECUTED,
                        reason + " (" + c.reason() + ")")
                        : new Decision(c.status(), c.certainty(), reason + " (" + c.reason() + ")");
            }
        };
    }
}
