package com.explore.aigateway.core.prompt;

/** Another request changed the same prompt at the same moment; the caller can re-read and retry. */
public class ConcurrentPromptChangeException extends RuntimeException {

    public ConcurrentPromptChangeException(String message, Throwable cause) {
        super(message, cause);
    }
}
