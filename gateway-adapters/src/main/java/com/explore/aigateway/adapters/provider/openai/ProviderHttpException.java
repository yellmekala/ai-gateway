package com.explore.aigateway.adapters.provider.openai;

/**
 * The provider answered with an error status. Carries the status and the provider's error code, and
 * nothing else: the body is read for the code and then discarded, because an error body can quote
 * the request back.
 */
public class ProviderHttpException extends RuntimeException {

    private final int status;
    private final String providerCode;

    public ProviderHttpException(int status, String providerCode) {
        super("provider returned HTTP " + status + (providerCode == null ? "" : " (" + providerCode + ")"));
        this.status = status;
        this.providerCode = providerCode;
    }

    public int status() {
        return status;
    }

    public String providerCode() {
        return providerCode;
    }
}
