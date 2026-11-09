package com.explore.aigateway.core.budget;

/** Redis could not be reached or did not answer in time. The outcome of a write is unknown. */
public class ProjectionUnavailableException extends RuntimeException {

    public ProjectionUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
