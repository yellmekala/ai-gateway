// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import java.util.List;

/**
 * D1.3.1: an agent tool step found no configured model that declares tool calling. A model that would otherwise
 * have served was left out because its catalogue row lacks {@code TOOL_CALLING}. The gateway refuses rather than
 * sending the tools to a model that would ignore them. Reasons name model keys and catalogue facts only.
 */
public class ToolsNotSupportedException extends NoEligibleModelException {

    public ToolsNotSupportedException(List<String> reasons) {
        super(reasons);
    }
}
