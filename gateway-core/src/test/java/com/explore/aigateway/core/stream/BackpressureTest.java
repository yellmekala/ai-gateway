// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Backpressure: a bounded buffer that refuses instead of growing (plan 7.5)")
class BackpressureTest {

    private static final Duration SHORT = Duration.ofMillis(20);

    @Test
    @DisplayName("with nobody consuming, exactly `capacity` chunks fit and the next offer is refused")
    void refusesWhenFull() throws Exception {
        StreamBuffer buffer = new StreamBuffer(4);
        for (int i = 0; i < 4; i++) {
            assertTrue(buffer.offer("c" + i, SHORT), "chunk " + i);
        }
        assertFalse(buffer.offer("one too many", SHORT));
        assertEquals(4, buffer.size());
        assertEquals(4, buffer.capacity());
    }

    @Test
    @DisplayName("a producer that never stops is bounded: a million offers leave at most `capacity` resident")
    void residentSizeNeverExceedsCapacity() throws Exception {
        StreamBuffer buffer = new StreamBuffer(8);
        int accepted = 0;
        for (int i = 0; i < 1_000_000; i++) {
            if (buffer.offer("x", Duration.ZERO)) {
                accepted++;
            }
            assertTrue(buffer.size() <= 8);
        }
        assertEquals(8, accepted);
    }

    @Test
    @DisplayName("a consumer that takes a chunk makes room again")
    void consumerMakesRoom() throws Exception {
        StreamBuffer buffer = new StreamBuffer(1);
        assertTrue(buffer.offer("a", SHORT));
        assertFalse(buffer.offer("b", SHORT));
        assertEquals("a", buffer.poll(SHORT));
        assertTrue(buffer.offer("b", SHORT));
    }

    @Test
    @DisplayName("order is preserved, and an empty poll returns null after its wait")
    void orderAndEmptyPoll() throws Exception {
        StreamBuffer buffer = new StreamBuffer(3);
        buffer.offer("1", SHORT);
        buffer.offer("2", SHORT);
        assertEquals("1", buffer.poll(SHORT));
        assertEquals("2", buffer.poll(SHORT));
        assertNull(buffer.poll(SHORT));
    }

    @Test
    @DisplayName("drained means the producer is done and everything it offered was taken")
    void drainedNeedsBoth() throws Exception {
        StreamBuffer buffer = new StreamBuffer(2);
        buffer.offer("a", SHORT);
        assertFalse(buffer.drained(), "producer still running");
        buffer.producerDone();
        assertFalse(buffer.drained(), "a chunk is still waiting");
        buffer.poll(SHORT);
        assertTrue(buffer.drained());
    }

    @Test
    @DisplayName("a buffer needs at least one slot")
    void needsASlot() {
        assertThrows(IllegalArgumentException.class, () -> new StreamBuffer(0));
    }

    @Test
    @DisplayName("a writer waiting out a long heartbeat is woken when the producer finishes, not after the interval")
    void producerDoneWakesTheWaitingWriter() throws Exception {
        StreamBuffer buffer = new StreamBuffer(4);
        assertTrue(buffer.offer("last", SHORT));
        assertEquals("last", buffer.poll(SHORT));
        Thread producer = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            buffer.producerDone();
        });
        long start = System.nanoTime();
        producer.start();
        assertNull(buffer.poll(Duration.ofSeconds(30)), "the wake-up is not a chunk");
        long waitedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(buffer.drained());
        assertTrue(waitedMs < 5_000, "woken by the producer, waited " + waitedMs + " ms of a 30 s interval");
        assertEquals(0, buffer.size());
        assertEquals(4, buffer.capacity());
    }
}
