package com.explore.aigateway.adapters.provider.openai;

/** A response arrived and does not fit the contract: no choices, no message, no text. */
public class ProviderResponseException extends RuntimeException {

    public ProviderResponseException(String reason) {
        super(reason);
    }
}
