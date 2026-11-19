// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.advisor;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phase 0 checklist items 2 and 3: proof that the advisor interface shape this
 * project's documentation assumes actually compiles against Spring AI 1.1.8.
 *
 * <p><strong>The compilation of this file is the test.</strong> An older shape
 * using {@code CallAroundAdvisor}, {@code AdvisedRequest} and
 * {@code AdvisedResponse} appears throughout tutorials and training material
 * and will not compile here. If this class builds, the documented shape is the
 * current one.
 *
 * <p><strong>ADR-13 demonstrated rather than asserted.</strong> This advisor
 * holds no policy. It counts invocations and delegates. Every governance
 * decision — ledger write, budget check, failure classification — lives in
 * plain services in gateway-core that are callable with no {@code ChatClient}
 * present, because they must also run on paths where no model call happens at
 * all: cache hits, idempotent replays, budget blocks.
 *
 * <p>If an advisor in this repository ever grows a conditional, that is the
 * signal that a policy has leaked out of core and into the framework's
 * lifecycle.
 *
 * <p>Note also what this class is <em>not</em>: it does not log the request or
 * the response. {@code SimpleLoggerAdvisor} does exactly that, which is why it
 * is banned outside local development — it would emit the payload this system
 * refuses to store.
 */
public class SpikeLedgerAdvisor implements CallAdvisor, StreamAdvisor {

    /** Outermost in the chain: the ledger observes everything inside it. */
    public static final int LEDGER_ORDER = Integer.MAX_VALUE;

    private final AtomicInteger callInvocations = new AtomicInteger();
    private final AtomicInteger streamInvocations = new AtomicInteger();

    @Override
    public String getName() {
        return "spike-ledger";
    }

    @Override
    public int getOrder() {
        return LEDGER_ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest chatClientRequest,
                                         CallAdvisorChain callAdvisorChain) {
        callInvocations.incrementAndGet();
        // Delegation only. In production this becomes a call into an
        // InvocationRecorder that lives in gateway-core and knows nothing
        // about ChatClient.
        return callAdvisorChain.nextCall(chatClientRequest);
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest chatClientRequest,
                                                 StreamAdvisorChain streamAdvisorChain) {
        streamInvocations.incrementAndGet();
        // The streaming interface is NOT symmetric with the blocking one: it
        // returns a Flux, so settlement cannot happen when this method returns.
        // It happens when the stream terminates — completion, error or client
        // disconnect — which is what makes PARTIAL_STREAM a distinct ledger
        // status rather than a variant of failure. Phase 7 builds that.
        return streamAdvisorChain.nextStream(chatClientRequest);
    }

    public int callInvocations() {
        return callInvocations.get();
    }

    public int streamInvocations() {
        return streamInvocations.get();
    }
}
