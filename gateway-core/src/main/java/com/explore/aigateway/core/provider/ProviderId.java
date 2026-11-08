package com.explore.aigateway.core.provider;

/**
 * The transport a model lives behind. Routing never selects one of these directly; it selects a
 * model, and the model knows its provider.
 */
public enum ProviderId {
    STUB,
    OPENAI,
    BEDROCK
}
