// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.stream;

import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.stream.StreamLifecycle.Accepted;
import com.explore.aigateway.core.stream.StreamSettlement.Decision;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Stream lifecycle and settlement (plan 7.2)")
class StreamLifecycleTest {

    private static StreamLifecycle.Terminal terminal(StreamEnd end) {
        return new StreamLifecycle.Terminal(end, null);
    }

    @Test
    @DisplayName("the first terminal wins and later ones are told they lost")
    void firstTerminalWins() {
        StreamLifecycle life = new StreamLifecycle(100);
        assertTrue(life.open());
        assertTrue(life.terminate(StreamEnd.CLIENT_DISCONNECTED));
        assertFalse(life.terminate(StreamEnd.COMPLETED));
        assertFalse(life.terminate(StreamEnd.OVERRUN));
        assertEquals(StreamEnd.CLIENT_DISCONNECTED, life.terminal().end());
        assertFalse(life.open());
    }

    @Test
    @DisplayName("under a race of every terminal at once, exactly one thread wins")
    void exactlyOneWinnerUnderRace() throws Exception {
        for (int round = 0; round < 200; round++) {
            StreamLifecycle life = new StreamLifecycle(100);
            FailureClassification failure = FailureClassification.unknownOutcome("timeout");
            AtomicInteger winners = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(5);
            List<Future<?>> done = new ArrayList<>();
            List<Runnable> contenders = List.of(
                    () -> { if (life.terminate(StreamEnd.COMPLETED)) winners.incrementAndGet(); },
                    () -> { if (life.terminate(StreamEnd.CLIENT_DISCONNECTED)) winners.incrementAndGet(); },
                    () -> { if (life.terminate(StreamEnd.OVERRUN)) winners.incrementAndGet(); },
                    () -> { if (life.terminate(StreamEnd.DEADLINE)) winners.incrementAndGet(); },
                    () -> { if (life.terminate(failure)) winners.incrementAndGet(); });
            for (Runnable contender : contenders) {
                done.add(pool.submit(() -> {
                    go.await();
                    contender.run();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : done) {
                f.get();
            }
            pool.shutdown();
            assertEquals(1, winners.get(), "round " + round);
            assertFalse(life.open());
        }
    }

    @Test
    @DisplayName("a classification goes with PROVIDER_FAILED and nothing else")
    void classificationOnlyWithProviderFailed() {
        assertThrows(IllegalArgumentException.class,
                () -> new StreamLifecycle.Terminal(StreamEnd.PROVIDER_FAILED, null));
        assertThrows(IllegalArgumentException.class,
                () -> new StreamLifecycle.Terminal(StreamEnd.COMPLETED, FailureClassification.unknownOutcome("x")));
    }

    @Test
    @DisplayName("chunks are counted and kept in order, and the output cap ends the stream instead of growing")
    void acceptCountsAndCaps() {
        StreamLifecycle life = new StreamLifecycle(10);
        assertEquals(Accepted.YES, life.accept("abcd"));
        assertEquals(Accepted.YES, life.accept("efgh"));
        assertEquals("abcdefgh", life.text());
        assertEquals(2, life.chunks());
        assertEquals(Accepted.OVER_CAP, life.accept("ijk"));
        assertEquals(StreamEnd.OVERRUN, life.terminal().end());
        assertEquals("abcdefgh", life.text(), "the chunk that crossed the cap was not stored");
        assertEquals(Accepted.CLOSED, life.accept("z"));
        assertEquals(2, life.chunks());
    }

    @Test
    @DisplayName("toString carries no text")
    void toStringIsRedacted() {
        StreamLifecycle life = new StreamLifecycle(100);
        life.accept("secret-text-1234");
        assertFalse(life.toString().contains("secret-text-1234"));
    }

    @Test
    @DisplayName("completed is OK and executed")
    void completedIsOk() {
        Decision d = StreamSettlement.decide(terminal(StreamEnd.COMPLETED), 12);
        assertEquals(InvocationStatus.OK, d.status());
        assertEquals(ExecutionCertainty.EXECUTED, d.certainty());
    }

    @Test
    @DisplayName("cut after a chunk is PARTIAL_STREAM and executed: the provider ran, so the reservation settles")
    void cutAfterChunkIsPartialAndExecuted() {
        for (StreamEnd end : List.of(StreamEnd.CLIENT_DISCONNECTED, StreamEnd.OVERRUN, StreamEnd.DEADLINE)) {
            Decision d = StreamSettlement.decide(terminal(end), 3);
            assertEquals(InvocationStatus.PARTIAL_STREAM, d.status(), end.name());
            assertEquals(ExecutionCertainty.EXECUTED, d.certainty(), end.name());
        }
    }

    @Test
    @DisplayName("cut before the first chunk is UNKNOWN_OUTCOME: sent, nothing back, held and not guessed")
    void cutBeforeFirstChunkIsUnknown() {
        for (StreamEnd end : List.of(StreamEnd.CLIENT_DISCONNECTED, StreamEnd.OVERRUN, StreamEnd.DEADLINE)) {
            Decision d = StreamSettlement.decide(terminal(end), 0);
            assertEquals(InvocationStatus.UNKNOWN_OUTCOME, d.status(), end.name());
            assertEquals(ExecutionCertainty.UNKNOWN, d.certainty(), end.name());
        }
    }

    @Test
    @DisplayName("a provider failure with no chunk keeps the adapter's classification")
    void providerFailureBeforeChunkKeepsClassification() {
        Decision notSent = StreamSettlement.decide(new StreamLifecycle.Terminal(StreamEnd.PROVIDER_FAILED,
                FailureClassification.notSent("connection refused")), 0);
        assertEquals(InvocationStatus.NOT_SENT, notSent.status());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, notSent.certainty());
        Decision unknown = StreamSettlement.decide(new StreamLifecycle.Terminal(StreamEnd.PROVIDER_FAILED,
                FailureClassification.unknownOutcome("read timeout")), 0);
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, unknown.status());
    }

    @Test
    @DisplayName("a provider failure after a chunk is PARTIAL_STREAM and executed, never a retry candidate")
    void providerFailureAfterChunkIsPartial() {
        Decision d = StreamSettlement.decide(new StreamLifecycle.Terminal(StreamEnd.PROVIDER_FAILED,
                FailureClassification.notSent("looks retryable")), 2);
        assertEquals(InvocationStatus.PARTIAL_STREAM, d.status());
        assertEquals(ExecutionCertainty.EXECUTED, d.certainty());
    }

    @Test
    @DisplayName("the reason names the end and the count, and carries no text")
    void reasonIsBounded() {
        Decision d = StreamSettlement.decide(terminal(StreamEnd.CLIENT_DISCONNECTED), 7);
        assertEquals("stream client_disconnected after 7 chunk(s)", d.reason());
    }
}
