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
