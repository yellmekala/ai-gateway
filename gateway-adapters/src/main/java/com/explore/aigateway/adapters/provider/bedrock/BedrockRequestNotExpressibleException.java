package com.explore.aigateway.adapters.provider.bedrock;

/** The normalized request asks for something Converse cannot express; it is never sent. Fixed phrase only. */
final class BedrockRequestNotExpressibleException extends RuntimeException {
    BedrockRequestNotExpressibleException(String reason) {
        super(reason, null, false, false);
    }
}
