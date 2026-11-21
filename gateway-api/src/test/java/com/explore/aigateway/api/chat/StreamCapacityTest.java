// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.api.invocation.InvocationService.OpenStream;
import com.explore.aigateway.api.invocation.InvocationService.StreamOpening;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.tenant.TenantContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PLATFORM_FACTS 1c: {@code STREAM_CAPACITY}. When the stream executor refuses the writer task (in practice only while
 * the executor is shutting down, because it is one virtual thread per task), the admitted stream is abandoned, which
 * writes the NOT_SENT ledger row and releases the reservation (that part is held by
 * {@code LedgerCompletenessTest.abandonedStreamIsNotSent}), and the caller gets 503 with {@code Retry-After: 1}.
 */
class StreamCapacityTest {

    @Test
    @DisplayName("a refused stream writer abandons the admitted stream and answers 503 STREAM_CAPACITY, Retry-After 1")
    void rejectedExecutorGivesStreamCapacity() {
        UUID correlationId = UUID.randomUUID();
        OpenStream open = mock(OpenStream.class);
        when(open.correlationId()).thenReturn(correlationId);

        InvocationService service = mock(InvocationService.class);
        when(service.openStream(any(), anyString(), any())).thenReturn(new StreamOpening.Open(open));

        TenantContextFactory tenants = mock(TenantContextFactory.class);
        when(tenants.current()).thenReturn(new TenantContext("tenant-a", "user-1", Set.of("GATEWAY_CONSUMER")));

        ExecutorService refusing = mock(ExecutorService.class);
        org.mockito.Mockito.doThrow(new RejectedExecutionException("shut down")).when(refusing).execute(any());

        GatewayProperties properties = mock(GatewayProperties.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(properties.streaming().maxDuration()).thenReturn(Duration.ofSeconds(75));

        StreamController controller = new StreamController(service, tenants, refusing, properties);
        ChatRequest request = new ChatRequest(TaskClass.SUMMARY,
                List.of(new ChatRequest.ChatMessage(MessageRole.USER, "hello")), null, null);

        GatewayException e = assertThrows(GatewayException.class, () -> controller.stream("key-12345678", request));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.status());
        assertEquals("STREAM_CAPACITY", e.code());
        assertEquals(1L, e.retryAfterSeconds());
        verify(open).abandon();
    }
}
