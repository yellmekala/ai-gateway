package com.explore.aigateway.api.ledger;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Read one ledger row by id, for the caller's own tenant.
 * <p>
 * Another tenant's id returns 404, exactly like an id that does not exist. The tenant goes into the
 * query itself, so there is no "load then check" step that could leak through timing or a mistaken
 * branch.
 */
@RestController
@RequestMapping("/api/v1/invocations")
public class InvocationQueryController {

    private final LedgerStore ledgerStore;
    private final TenantContextFactory tenants;

    public InvocationQueryController(LedgerStore ledgerStore, TenantContextFactory tenants) {
        this.ledgerStore = ledgerStore;
        this.tenants = tenants;
    }

    @GetMapping("/{invocationId}")
    public InvocationView get(@PathVariable UUID invocationId) {
        LedgerEntry entry = ledgerStore.findById(tenants.current().tenantId(), invocationId)
                .orElseThrow(() -> GatewayException.notFound("Invocation"));
        return InvocationView.from(entry);
    }
}
