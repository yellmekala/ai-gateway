package com.explore.aigateway.core.budget;

/** Lifecycle of one reservation. Only RESERVED and UNKNOWN_OUTCOME hold capacity. */
public enum ReservationState {
    RESERVED,
    SETTLED,
    RELEASED,
    UNKNOWN_OUTCOME,
    EXPIRED;

    public boolean holdsCapacity() {
        return this == RESERVED || this == UNKNOWN_OUTCOME;
    }
}
