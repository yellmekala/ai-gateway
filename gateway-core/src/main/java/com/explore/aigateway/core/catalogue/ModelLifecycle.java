package com.explore.aigateway.core.catalogue;

/**
 * Where a model is in the provider's schedule. A deprecated model still serves; a retired one is
 * never selected, whatever the configuration says.
 */
public enum ModelLifecycle {
    ACTIVE,
    DEPRECATED,
    RETIRED;

    public boolean servable() {
        return this != RETIRED;
    }
}
