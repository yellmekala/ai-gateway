// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

/**
 * The structured identifiers the pattern detectors look for. Each has a checksum or a strict format,
 * so a match is more than "some digits". Free-form personal data (names, addresses, account
 * descriptions) has no such structure and is not detected: this is pattern-based detection and
 * masking, not DLP.
 */
public enum DetectorType {
    EMAIL,
    PAYMENT_CARD,
    IBAN,
    US_SSN,
    IN_PAN,
    IN_AADHAAR,
    PHONE_INTERNATIONAL
}
