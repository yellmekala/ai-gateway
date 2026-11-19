// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.export;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Plan 11.12: the gateway with the export on, against an S3-compatible store in a container.
 * <p>
 * <b>Store substitution, recorded:</b> the plan says MinIO, but MinIO's images are no longer pullable from Docker Hub
 * or quay.io (checked 2026-11-12). Adobe's S3Mock is used instead. It speaks the S3 API the adapter uses (put, list,
 * batch delete, head) and records the requested server-side encryption, but it does not encrypt: the tests prove the
 * adapter <em>asks</em> for encryption on every object. Encryption at rest is S3's, in the reference deployment.
 */
abstract class AbstractExportIT extends AbstractApiIT {

    static final String BUCKET = "ledger-exports";
    static final String OPERATOR = TestTokens.token("platform", "operator-export", List.of("GATEWAY_OPERATOR"));

    static final GenericContainer<?> S3 = new GenericContainer<>(DockerImageName.parse("adobe/s3mock:5.2.3"))
            .withEnv("COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS", BUCKET)
            .withExposedPorts(9090)
            .waitingFor(Wait.forHttp("/" + BUCKET).forPort(9090))
            .withStartupTimeout(Duration.ofMinutes(2));

    static {
        S3.start();
        // The AWS default chain reads these, as a deployment's task role would supply real ones. Not keys.
        System.setProperty("aws.accessKeyId", "s3mock-local");
        System.setProperty("aws.secretAccessKey", "s3mock-local");
    }

    @DynamicPropertySource
    static void export(DynamicPropertyRegistry registry) {
        registry.add("gateway.export.enabled", () -> "true");
        registry.add("gateway.export.bucket", () -> BUCKET);
        registry.add("gateway.export.endpoint", () -> "http://" + S3.getHost() + ":" + S3.getMappedPort(9090));
        registry.add("gateway.export.path-style", () -> "true");
    }

    /** A few calls on the stub for a fresh tenant: ledger rows to export. */
    String tenantWithCalls(String prefix, int calls) {
        String tenant = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < calls; i++) {
            Reply r = chat(TestTokens.consumer(tenant), "exp-" + UUID.randomUUID(),
                    chatBody("EXPORT-MARKER-" + tenant + " summarise account " + i));
            if (r.status() != 200) {
                throw new IllegalStateException("setup call failed: " + r.status());
            }
        }
        return tenant;
    }
}
