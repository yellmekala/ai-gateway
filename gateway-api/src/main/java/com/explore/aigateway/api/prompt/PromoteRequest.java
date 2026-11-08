package com.explore.aigateway.api.prompt;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Body of the promote endpoint.
 * <p>
 * {@code candidateChecksum} is the checksum the caller reviewed (it is on the version and diff
 * responses). {@code expectedActiveVersion} is the version the caller believes is active now, or
 * null if they believe none is. Both are required in spirit: a promotion that does not say what it
 * reviewed and what it replaces cannot be checked against either.
 */
public record PromoteRequest(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String candidateChecksum,
                             Integer expectedActiveVersion) {
}
