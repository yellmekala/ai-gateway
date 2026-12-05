// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

/**
 * Singleton container base for every integration test in this module.
 *
 * <p><strong>The containers are started once per JVM, in a static initialiser,
 * and never stopped.</strong> Ryuk reaps them when the JVM exits. There is
 * deliberately no {@code @Testcontainers} annotation and no {@code @Container}
 * field: those manage lifecycle <em>per test class</em>, which on a four-core
 * machine turns a three-minute suite into a twenty-minute one. This is a
 * hardware constraint, not a style preference.
 *
 * <p><strong>pgvector from the start.</strong> The image is
 * {@code pgvector/pgvector:pg17} even though no vector column exists before
 * Phase 4. Swapping the image later would mean re-verifying every migration
 * written against the plain postgres image in between — cheaper to pay now.
 *
 * <p><strong>No Spring here.</strong> This module's integration tests exercise
 * adapters against real infrastructure, not an application context. When a test
 * needs a context, it belongs in gateway-api.
 *
 * <p>Subclasses read connection details from the accessors below rather than
 * touching the container fields, so the wiring can change without every test
 * changing with it.
 */
public abstract class AbstractIT {

    private static final DockerImageName POSTGRES_IMAGE =
            DockerImageName.parse("pgvector/pgvector:pg17")
                    .asCompatibleSubstituteFor("postgres");

    private static final DockerImageName REDIS_IMAGE =
            DockerImageName.parse("redis:7-alpine");

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(POSTGRES_IMAGE)
                    .withDatabaseName("gateway")
                    .withUsername("gateway")
                    .withPassword("gateway")
                    .withStartupTimeout(Duration.ofMinutes(3));

    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(REDIS_IMAGE)
                    .withExposedPorts(6379)
                    .waitingFor(Wait.forListeningPort())
                    .withStartupTimeout(Duration.ofMinutes(2));

    static {
        // Started in parallel would be marginally faster, but sequential start
        // gives a readable failure when Docker is unavailable, which is the
        // failure most likely to happen on a fresh machine.
        POSTGRES.start();
        REDIS.start();
    }

    protected static String postgresJdbcUrl() {
        return POSTGRES.getJdbcUrl();
    }

    protected static String postgresUsername() {
        return POSTGRES.getUsername();
    }

    protected static String postgresPassword() {
        return POSTGRES.getPassword();
    }

    protected static String redisHost() {
        return REDIS.getHost();
    }

    protected static int redisPort() {
        return REDIS.getMappedPort(6379);
    }
}
