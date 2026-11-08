package com.explore.aigateway.adapters.advisor;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;

import java.util.List;

/**
 * Minimal {@link CallAdvisorChain} stub: records whether it was called and
 * returns a fixed response.
 *
 * <p>Hand-written rather than mocked, deliberately. A mocking framework here
 * would be a dependency carried to avoid writing thirty lines, and it would
 * hide interface drift — which is exactly what this class is meant to expose.
 * When Spring AI changes the chain contract, this stops compiling, and that is
 * the desired signal.
 *
 * <p>Note {@code copy(CallAdvisor)}: the chain supports being re-entered from
 * within an advisor, which is how recursive tool-call handling works. This
 * project does not use tool calling (ADR scope), so the stub returns itself.
 */
final class RecordingCallAdvisorChain implements CallAdvisorChain {

    private final ChatClientResponse response;
    private boolean called;

    RecordingCallAdvisorChain(ChatClientResponse response) {
        this.response = response;
    }

    @Override
    public ChatClientResponse nextCall(ChatClientRequest chatClientRequest) {
        called = true;
        return response;
    }

    @Override
    public List<CallAdvisor> getCallAdvisors() {
        return List.of();
    }

    @Override
    public CallAdvisorChain copy(CallAdvisor callAdvisor) {
        // Re-entry is only meaningful for recursive advisors. Returning this
        // keeps the stub honest about not supporting that case rather than
        // pretending to.
        return this;
    }

    boolean wasCalled() {
        return called;
    }
}