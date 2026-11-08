package com.explore.aigateway.core.ledger;

/**
 * How long a ledger row is kept. Retention works by dropping whole monthly partitions, so the class
 * is recorded per row and the drop job only removes a partition once every class in it has expired.
 */
public enum RetentionClass {
    STANDARD,
    EXTENDED
}
