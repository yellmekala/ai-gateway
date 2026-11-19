// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tokens;

import com.explore.aigateway.core.invocation.Message;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;

import java.util.List;

/**
 * Pre-call token estimates, in the selected model's encoding.
 * <p>
 * An estimate, never a settlement figure. Chat formats add per-message framing the text does not
 * show; {@link #MESSAGE_OVERHEAD} and {@link #REPLY_PRIMING} add a little more than the documented
 * framing, so the estimate leans high. A tenant briefly under-served is a better failure than one
 * over-spent.
 */
public final class TokenEstimator {

    static final int MESSAGE_OVERHEAD = 4;
    static final int REPLY_PRIMING = 3;

    private final EncodingRegistry registry = Encodings.newLazyEncodingRegistry();

    public int estimateInput(List<Message> messages, String encodingName) {
        Encoding encoding = encoding(encodingName);
        int total = REPLY_PRIMING;
        for (Message message : messages) {
            total += MESSAGE_OVERHEAD + encoding.countTokens(message.content());
        }
        return total;
    }

    public int count(String text, String encodingName) {
        return encoding(encodingName).countTokens(text);
    }

    public boolean knows(String encodingName) {
        return EncodingType.fromName(encodingName).isPresent();
    }

    private Encoding encoding(String name) {
        EncodingType type = EncodingType.fromName(name)
                .orElseThrow(() -> new IllegalArgumentException("unknown token encoding: " + name));
        return registry.getEncoding(type);
    }
}
