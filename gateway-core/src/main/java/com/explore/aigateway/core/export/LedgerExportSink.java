// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.export;

import java.util.List;

/**
 * Where ledger exports are written (ADR-19): object storage, S3 in the reference deployment, MinIO locally.
 * <p>
 * Every method takes the tenant and stays inside {@link LedgerExportPolicy#tenantPrefix}: there is no way to list or
 * delete across tenants through this port, the same rule as tenant-scoped repositories.
 */
public interface LedgerExportSink {

    /** Writes one object, encrypted at rest by the store. {@code key} must lie under the tenant's prefix. */
    void put(String tenantId, String key, byte[] body);

    /** The tenant's export object keys. */
    List<String> keys(String tenantId);

    /** Deletes everything under the tenant's prefix; returns how many objects were removed. The purge path. */
    int purge(String tenantId);
}
