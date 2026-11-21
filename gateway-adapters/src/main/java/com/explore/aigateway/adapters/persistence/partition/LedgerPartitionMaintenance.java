// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.partition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps monthly ledger partitions created ahead of time.
 * <p>
 * Monthly partitioning on its own solves nothing. If next month's partition does not exist on the
 * first of the month, every ledger insert fails, and since every terminal path writes a ledger row,
 * every request fails. This job keeps a horizon of months ahead and reports how far that horizon
 * actually reaches, so an alert can fire long before it runs out.
 * <p>
 * Plain JDBC, no Spring: the scheduling lives in the api module, the decision about what to create
 * lives here and is testable against a real database without an application context.
 */
public class LedgerPartitionMaintenance {

    private static final Logger log = LoggerFactory.getLogger(LedgerPartitionMaintenance.class);
    private static final DateTimeFormatter SUFFIX = DateTimeFormatter.ofPattern("yyyy_MM");

    private final DataSource dataSource;
    private final Clock clock;
    private final int monthsAhead;

    public LedgerPartitionMaintenance(DataSource dataSource, Clock clock, int monthsAhead) {
        if (monthsAhead < 1) {
            throw new IllegalArgumentException("monthsAhead must be at least 1");
        }
        this.dataSource = dataSource;
        this.clock = clock;
        this.monthsAhead = monthsAhead;
    }

    /** Creates any missing partition from the current month to {@code monthsAhead}. Returns names created. */
    public List<String> ensureFuturePartitions() {
        YearMonth current = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        List<String> created = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            for (int i = 0; i <= monthsAhead; i++) {
                YearMonth month = current.plusMonths(i);
                String name = partitionName(month);
                if (!exists(connection, name)) {
                    create(connection, name, month);
                    created.add(name);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Ledger partition maintenance failed", e);
        }
        if (!created.isEmpty()) {
            log.info("Created ledger partitions {}", created);
        }
        return created;
    }

    /**
     * Number of whole months, counted from the current one, that have a partition with no gap.
     * The alert threshold compares against this, not against "did the job run".
     */
    public int horizonMonths() {
        YearMonth current = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        int horizon = 0;
        try (Connection connection = dataSource.getConnection()) {
            while (horizon < 120 && exists(connection, partitionName(current.plusMonths(horizon)))) {
                horizon++;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read ledger partition horizon", e);
        }
        return horizon;
    }

    static String partitionName(YearMonth month) {
        return "invocation_ledger_" + month.format(SUFFIX);
    }

    private static boolean exists(Connection connection, String name) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static void create(Connection connection, String name, YearMonth month) throws SQLException {
        LocalDate from = month.atDay(1);
        LocalDate to = month.plusMonths(1).atDay(1);
        // Identifiers cannot be bound parameters. The name is built only from a YearMonth, never from
        // input, so the formatting below cannot carry anything but digits and underscores.
        String sql = "CREATE TABLE IF NOT EXISTS " + name
                + " PARTITION OF invocation_ledger FOR VALUES FROM ('" + from + "') TO ('" + to + "')";
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
