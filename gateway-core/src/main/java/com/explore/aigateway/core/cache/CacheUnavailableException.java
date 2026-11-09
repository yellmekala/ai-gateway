package com.explore.aigateway.core.cache;

/** A cache tier failed. Never fatal to a request: the cache fails open (ADR-3). */
public class CacheUnavailableException extends RuntimeException {

    public CacheUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
