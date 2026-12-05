// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0 verification: the singleton container base actually starts, and both
 * dependencies accept connections.
 *
 * <p>This is checklist item 5 and part of item 10 — the foundation every later
 * integration test stands on. It asserts reachability and version, nothing
 * about schema or behaviour, because nothing else exists yet.
 *
 * <p>Redis is checked with a raw socket RESP {@code PING} rather than a client
 * library. At this increment a client would be a dependency carried solely to
 * prove a port is open, and the adapter that needs one has not been chosen yet.
 */
@DisplayName("Testcontainers singleton base starts Postgres and Redis")
class ContainersStartIT extends AbstractIT {

    @Test
    @DisplayName("both containers report running")
    void containersAreRunning() {
        assertTrue(POSTGRES.isRunning(), "Postgres container should be running");
        assertTrue(REDIS.isRunning(), "Redis container should be running");
    }

    @Test
    @DisplayName("Postgres accepts connections and reports version 16")
    void postgresIsReachable() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                postgresJdbcUrl(), postgresUsername(), postgresPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT version()")) {

            assertTrue(resultSet.next(), "version() should return a row");
            String version = resultSet.getString(1);

            assertTrue(version.contains("PostgreSQL 17"),
                    "Expected PostgreSQL 17, got: " + version);
        }
    }

    @Test
    @DisplayName("pgvector extension is available to be created")
    void pgvectorExtensionIsAvailable() throws Exception {
        // Availability, not installation. Flyway owns the actual CREATE
        // EXTENSION in a later phase, because the vector table carries
        // encrypted columns and tenant constraints that framework schema
        // initialisation would not create.
        try (Connection connection = DriverManager.getConnection(
                postgresJdbcUrl(), postgresUsername(), postgresPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                     "SELECT 1 FROM pg_available_extensions WHERE name = 'vector'")) {

            assertTrue(resultSet.next(),
                    "The 'vector' extension should be available in this image. "
                            + "If this fails the image is not a pgvector build.");
        }
    }

    @Test
    @DisplayName("Redis answers PING")
    void redisIsReachable() throws Exception {
        try (Socket socket = new Socket(redisHost(), redisPort());
             OutputStream out = socket.getOutputStream();
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {

            out.write("PING\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();

            assertEquals("+PONG", in.readLine(), "Redis should answer PING with PONG");
        }
    }
}
