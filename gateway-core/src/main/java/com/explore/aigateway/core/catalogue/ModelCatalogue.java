package com.explore.aigateway.core.catalogue;

import com.explore.aigateway.core.pricing.PriceEntry;

import java.time.Instant;
import java.util.Optional;

/** Read side of the capability catalogue and the versioned price list. */
public interface ModelCatalogue {

    Optional<ModelDescriptor> findModel(String modelKey);

    /** The entry with the latest {@code effectiveFrom} at or before {@code at}, for that model and region. */
    Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at);
}
