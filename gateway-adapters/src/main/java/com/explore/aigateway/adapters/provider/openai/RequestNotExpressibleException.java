package com.explore.aigateway.adapters.provider.openai;

/** Thrown while building the provider request, before anything is sent. */
public class RequestNotExpressibleException extends RuntimeException {

    public RequestNotExpressibleException(String reason) {
        super(reason);
    }
}
