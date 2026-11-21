// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.prompt.PromptDiff;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

/**
 * Prompt registry. Owners register versions and promote them; nobody edits one.
 * Every lookup is scoped to the caller's tenant, so another tenant's prompt is a 404 like any other
 * missing prompt.
 */
@RestController
@RequestMapping("/api/v1/prompts")
public class PromptController {

    private final PromptRegistryService registry;
    private final TenantContextFactory tenants;

    public PromptController(PromptRegistryService registry, TenantContextFactory tenants) {
        this.registry = registry;
        this.tenants = tenants;
    }

    @PostMapping
    public ResponseEntity<PromptViews.VersionSummary> register(@Valid @RequestBody RegisterPromptRequest request) {
        PromptVersion created = registry.register(tenants.current(), request.toDefinition());
        URI location = URI.create("/api/v1/prompts/" + created.promptId() + "/versions/" + created.version());
        return ResponseEntity.created(location).body(PromptViews.VersionSummary.of(created));
    }

    @GetMapping
    public List<PromptStore.PromptSummary> list() {
        return registry.list(tenants.current());
    }

    @GetMapping("/{promptId}/versions")
    public List<PromptViews.VersionSummary> versions(@PathVariable String promptId) {
        return registry.versions(tenants.current(), promptId).stream().map(PromptViews.VersionSummary::of).toList();
    }

    @GetMapping("/{promptId}/versions/{version}")
    public PromptViews.VersionDetail version(@PathVariable String promptId, @PathVariable int version) {
        return PromptViews.VersionDetail.of(registry.version(tenants.current(), promptId, version));
    }

    @GetMapping("/{promptId}/diff")
    public PromptDiff diff(@PathVariable String promptId, @RequestParam int from, @RequestParam int to) {
        return registry.diff(tenants.current(), promptId, from, to);
    }

    @PostMapping("/{promptId}/versions/{version}/promote")
    public PromptViews.Promotion promote(@PathVariable String promptId, @PathVariable int version,
                                         @Valid @RequestBody PromoteRequest request) {
        return registry.promote(tenants.current(), promptId, version, request.candidateChecksum(),
                request.expectedActiveVersion(), request.evalRunId());
    }
}
