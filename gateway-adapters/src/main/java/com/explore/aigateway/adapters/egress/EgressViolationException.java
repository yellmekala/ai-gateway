package com.explore.aigateway.adapters.egress;

/** A configured destination broke an egress rule. Thrown at startup, so a bad base URL stops the deploy. */
public class EgressViolationException extends RuntimeException {

    public EgressViolationException(String message) {
        super(message);
    }
}
