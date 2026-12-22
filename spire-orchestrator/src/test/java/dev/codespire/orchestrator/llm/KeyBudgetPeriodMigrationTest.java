package dev.codespire.orchestrator.llm;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The functions of V158 that say when a key's budget period starts and when the next one does. */
@QuarkusTest
class KeyBudgetPeriodMigrationTest extends ProviderKeysMigrationFixture {

    /** Reset day 31 falls on the last day of a shorter month, and the reset instant opens the new period. */
    @Test
    void aBudgetPeriodRunsFromResetToReset() throws SQLException {
        inStagedSchema(c -> { }, c -> {
            assertPeriod(c, new Period(31, "2027-02-15T12:00:00Z", "2027-01-31T00:00:00Z", "2027-02-28T00:00:00Z"));
            assertPeriod(c, new Period(31, "2027-02-27T23:59:59Z", "2027-01-31T00:00:00Z", "2027-02-28T00:00:00Z"));
            assertPeriod(c, new Period(31, "2027-02-28T00:00:00Z", "2027-02-28T00:00:00Z", "2027-03-31T00:00:00Z"));
            assertPeriod(c, new Period(31, "2027-03-30T12:00:00Z", "2027-02-28T00:00:00Z", "2027-03-31T00:00:00Z"));
            assertPeriod(c, new Period(30, "2028-02-29T00:00:00Z", "2028-02-29T00:00:00Z", "2028-03-30T00:00:00Z"));
            assertPeriod(c, new Period(15, "2027-01-10T00:00:00Z", "2026-12-15T00:00:00Z", "2027-01-15T00:00:00Z"));
            assertPeriod(c, new Period(1, "2026-12-31T23:59:59Z", "2026-12-01T00:00:00Z", "2027-01-01T00:00:00Z"));
            assertPeriod(c, new Period(1, "2027-01-01T00:00:00Z", "2027-01-01T00:00:00Z", "2027-02-01T00:00:00Z"));
            assertPeriod(c, new Period(29, "2028-02-28T23:59:59Z", "2028-01-29T00:00:00Z", "2028-02-29T00:00:00Z"));
            assertPeriod(c, new Period(29, "2028-02-29T12:00:00Z", "2028-02-29T00:00:00Z", "2028-03-29T00:00:00Z"));
        });
    }

    /** 23:30 UTC on 31 January is already February in Auckland; the period is still the UTC one. */
    @Test
    void theSessionTimeZoneDoesNotMoveABudgetPeriod() throws SQLException {
        inStagedSchema(c -> { }, c -> {
            try {
                run(c, "SET TIME ZONE 'Pacific/Auckland'");
                assertPeriod(c, new Period(1, "2027-01-31T23:30:00Z", "2027-01-01T00:00:00Z", "2027-02-01T00:00:00Z"));
            } finally {
                run(c, "RESET TIME ZONE");
            }
        });
    }

    private record Period(int resetDay, String at, String start, String next) {
    }

    private static void assertPeriod(Connection c, Period expected) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT key_budget_start(?, CAST(? AS timestamptz)),"
                + " key_budget_next(?, CAST(? AS timestamptz))")) {
            ps.setInt(1, expected.resetDay());
            ps.setString(2, expected.at());
            ps.setInt(3, expected.resetDay());
            ps.setString(4, expected.at());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertEquals(Instant.parse(expected.start()), rs.getObject(1, OffsetDateTime.class).toInstant(), "start of " + expected);
                assertEquals(Instant.parse(expected.next()), rs.getObject(2, OffsetDateTime.class).toInstant(), "next of " + expected);
            }
        }
    }
}
