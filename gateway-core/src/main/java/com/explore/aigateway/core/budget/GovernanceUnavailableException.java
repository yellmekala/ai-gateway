package com.explore.aigateway.core.budget;

import java.util.UUID;

/**
 * The budget control cannot vouch for this call, so the call does not happen (ADR-3). Carries the
 * reservation id when one was committed but its projection did not land: the reconciler releases it.
 */
public class GovernanceUnavailableException extends RuntimeException {

    private final transient UUID reservationId;

    public GovernanceUnavailableException(String message, UUID reservationId, Throwable cause) {
        super(message, cause);
        this.reservationId = reservationId;
    }

    public UUID reservationId() {
        return reservationId;
    }
}
