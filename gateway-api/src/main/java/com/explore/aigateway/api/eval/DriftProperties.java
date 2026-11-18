package com.explore.aigateway.api.eval;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Scheduled drift check against a frozen baseline (D1.2.4). Off by default: on a real provider every run is a set of
 * paid calls. The calls go through the normal governed path (ledger, budget, screening) under a dedicated tenant.
 *
 * @param enabled          run on {@code cron}
 * @param cron             Spring cron, default 03:00 UTC daily
 * @param baselineLocation Spring resource of the frozen baseline file; required when enabled
 * @param tenantId         the tenant the drift calls are charged and recorded under
 * @param subject          the subject recorded on those calls
 */
@Validated
@ConfigurationProperties(prefix = "gateway.eval.drift")
public record DriftProperties(@DefaultValue("false") boolean enabled,
                              @DefaultValue("0 0 3 * * *") @NotBlank String cron,
                              @DefaultValue("") String baselineLocation,
                              @DefaultValue("eval-drift") @NotBlank String tenantId,
                              @DefaultValue("system-eval-drift") @NotBlank String subject) {
}
