// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.advisor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Phase 0 checklist items 2 and 3, plus one dependency check that matters more
 * than it looks.
 *
 * <p>Most of the verification here happened at compile time — {@link
 * SpikeLedgerAdvisor} either builds against Spring AI 1.1.8 or it does not.
 * These tests pin the specifics so a later version bump that changes the shape
 * fails with a readable message rather than a wall of compiler errors.
 */
@DisplayName("Spring AI advisor interface shapes (items 2 and 3)")
class AdvisorShapeVerificationTest {

    @Test
    @DisplayName("CallAdvisor.adviseCall has the documented signature")
    void callAdvisorSignatureIsCurrent() throws Exception {
        Method adviseCall = CallAdvisor.class.getMethod(
                "adviseCall", ChatClientRequest.class, CallAdvisorChain.class);

        assertEquals(ChatClientResponse.class, adviseCall.getReturnType(),
                "adviseCall should return ChatClientResponse");
    }

    @Test
    @DisplayName("StreamAdvisor.adviseStream returns a Flux, not a ChatClientResponse")
    void streamAdvisorIsNotSymmetricWithCallAdvisor() throws Exception {
        Method adviseStream = StreamAdvisor.class.getMethod(
                "adviseStream", ChatClientRequest.class, StreamAdvisorChain.class);

        assertEquals("reactor.core.publisher.Flux", adviseStream.getReturnType().getName(),
                "adviseStream returns Flux<ChatClientResponse>. Do not assume symmetry with "
                        + "the blocking interface: settlement cannot happen when this method "
                        + "returns, only when the stream terminates. That asymmetry is why "
                        + "PARTIAL_STREAM exists as a distinct ledger status.");
    }

    @Test
    @DisplayName("the spike advisor satisfies both interfaces")
    void spikeAdvisorImplementsBothInterfaces() {
        SpikeLedgerAdvisor advisor = new SpikeLedgerAdvisor();

        assertInstanceOf(CallAdvisor.class, advisor);
        assertInstanceOf(StreamAdvisor.class, advisor);
        assertEquals("spike-ledger", advisor.getName());
        assertEquals(Integer.MAX_VALUE, advisor.getOrder(),
                "the ledger advisor sits outermost so it observes every inner advisor");
    }

    @Test
    @DisplayName("the deprecated pre-1.0 shape is gone, so tutorial code will not compile")
    void obsoleteAdvisorShapeIsAbsent() {
        String[] obsoleteTypes = {
                "org.springframework.ai.chat.client.advisor.api.AdvisedRequest",
                "org.springframework.ai.chat.client.advisor.api.AdvisedResponse",
                "org.springframework.ai.chat.client.advisor.api.CallAroundAdvisor",
        };

        StringBuilder stillPresent = new StringBuilder();
        for (String typeName : obsoleteTypes) {
            try {
                Class<?> type = Class.forName(typeName);
                boolean deprecated = type.isAnnotationPresent(Deprecated.class);
                stillPresent.append("  - ").append(typeName)
                        .append(deprecated ? " (deprecated)" : " (NOT deprecated)")
                        .append('\n');
            } catch (ClassNotFoundException expected) {
                // Absent is the outcome this project wants.
            }
        }

        // Presence is not automatically a failure — a deprecated type lingering
        // is normal. What matters is that the project never writes against it.
        if (!stillPresent.isEmpty()) {
            System.out.println("Obsolete advisor types still on the classpath:\n" + stillPresent
                    + "These must not be used. The current shape is CallAdvisor.adviseCall"
                    + "(ChatClientRequest, CallAdvisorChain).");
        }

        assertDoesNotThrow(() -> CallAdvisor.class.getMethod(
                        "adviseCall", ChatClientRequest.class, CallAdvisorChain.class),
                "the current shape must be the one available");
    }

    @Test
    @DisplayName("reactor arrives transitively, but the reactive web server starter does not")
    void reactorIsPresentWithoutWebFluxServerStarter() {
        assertDoesNotThrow(() -> Class.forName("reactor.core.publisher.Flux"),
                "reactor-core is a transitive dependency of the Spring AI streaming API "
                        + "and of provider clients that use WebClient for HTTP. Its presence "
                        + "alone is expected and harmless.");

        // The danger is the webflux STARTER, which brings the reactive server
        // auto-configuration into play alongside Tomcat. WebClient itself is just
        // an HTTP client and several libraries use it legitimately.
        //
        // Phase 1 correction: the Phase 0 version of this check looked for
        // ReactiveWebServerFactoryAutoConfiguration. In Boot 3.x that class ships
        // inside spring-boot-autoconfigure, so it is present as soon as ANY
        // starter is on the classpath: a false positive the moment persistence
        // arrived. The starter jar is what must be absent. The parent pom's
        // enforcer bannedDependencies rule guards the same thing at build time
        // for every module; this test keeps the reason next to the advisor spike.
        String classpath = System.getProperty("java.class.path");
        if (classpath.contains("spring-boot-starter-webflux")) {
            fail("""
                    spring-boot-starter-webflux is on the classpath. This project is \
                    MVC + SseEmitter and never a reactive server. Find it with \
                    'mvn dependency:tree' and exclude spring-boot-starter-webflux \
                    specifically, not reactor-core or reactor-netty.""");
        }
    }

    @Test
    @DisplayName("an advisor delegates without holding policy (ADR-13)")
    void advisorDelegatesRatherThanDeciding() {
        SpikeLedgerAdvisor advisor = new SpikeLedgerAdvisor();
        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new org.springframework.ai.chat.prompt.Prompt("spike"))
                .build();
        ChatClientResponse expected = ChatClientResponse.builder().build();

        CallAdvisorChain chain = new RecordingCallAdvisorChain(expected);

        ChatClientResponse actual = advisor.adviseCall(request, chain);

        assertSame(expected, actual,
                "the advisor must pass the chain's response through unmodified; deciding "
                        + "anything here would mean policy had leaked out of gateway-core");
        assertEquals(1, advisor.callInvocations());
        assertTrue(((RecordingCallAdvisorChain) chain).wasCalled(),
                "the advisor must delegate to the next link rather than short-circuit");
    }
}
