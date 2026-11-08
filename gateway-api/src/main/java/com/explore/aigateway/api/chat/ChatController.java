package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.api.security.TenantContextFactory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A governed completion. The {@code Idempotency-Key} header is mandatory: every call can cost money,
 * and a client that cannot retry safely will eventually retry unsafely.
 */
@RestController
@Validated
@RequestMapping("/api/v1")
public class ChatController {

    private final InvocationService invocationService;
    private final TenantContextFactory tenants;

    public ChatController(InvocationService invocationService, TenantContextFactory tenants) {
        this.invocationService = invocationService;
        this.tenants = tenants;
    }

    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 128) @Pattern(regexp = "[A-Za-z0-9._:-]+")
            String idempotencyKey,
            @Valid @RequestBody ChatRequest request) {

        InvocationResult result = invocationService.invoke(tenants.current(), idempotencyKey,
                new InvocationCommand(request.taskClass(), request.toMessages(), request.toSettings()));
        return ResponseEntity.ok()
                .header("X-Correlation-Id", result.correlationId().toString())
                .body(ChatResponse.from(result));
    }
}
