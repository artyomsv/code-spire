package dev.codespire.orchestrator.llm;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V157 on a populated database, in a private schema: migrate to V156, seed, migrate to V157. */
@QuarkusTest
class ProviderKeysMigrationTest {
    private static final String URL = "https://TEST-llm.example.test/v1";
    private static final String OLD = "2026-01-01T00:00:00Z";
    private static final String NEW = "2026-02-01T00:00:00Z";
    private static final String CHECK_VIOLATION = "23514";
    private static final String UNIQUE_VIOLATION = "23505";

    @Inject DataSource dataSource;

    /** The default wins over an older provider of the same URL, and a trailing slash is no difference. */
    @Test
    void aKeyJoinsTheDefaultProviderOfItsTypeAndUrl() throws SQLException {
        UUID chosen = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(UUID.randomUUID(), "openai", URL, "TRUE, FALSE", OLD));
            insert(c, new Provider(UUID.randomUUID(), "anthropic", URL, "TRUE, FALSE", OLD));
            insert(c, new Provider(chosen, "openai", URL, "TRUE, TRUE", NEW));
            insert(c, new Key(key, "TEST-key", "openai", URL + "/", OLD));
        }, c -> {
            assertEquals(chosen.toString(), providerOf(c, key));
            assertEquals("3", one(c, "SELECT count(*) FROM llm_provider"), "a matched key makes no provider");
        });
    }

    @Test
    void withNoDefaultTheOldestProviderIsChosen() throws SQLException {
        UUID oldest = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(UUID.randomUUID(), "openai", URL, "TRUE, FALSE", NEW));
            insert(c, new Provider(oldest, "openai", URL, "TRUE, FALSE", OLD));
            insert(c, new Key(key, "TEST-key", "openai", URL, OLD));
        }, c -> assertEquals(oldest.toString(), providerOf(c, key)));
    }

    /** Switched off is not erased: the row still holds its secret, so it needs an endpoint for when it is switched on. */
    @Test
    void aSwitchedOffKeyIsLinkedAndStaysOff() throws SQLException {
        UUID provider = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(provider, "openai", URL, "TRUE, TRUE", OLD));
            insert(c, new Key(key, "TEST-key", "openai", URL, OLD));
            run(c, "UPDATE harness_credential SET enabled = FALSE WHERE id = '" + key + "'");
        }, c -> {
            assertEquals(provider.toString(), providerOf(c, key));
            assertEquals("false", one(c, "SELECT CAST(enabled AS text) FROM harness_credential WHERE id = '" + key + "'"));
        });
    }

    /** Joining a switched-off provider would switch the key off too. */
    @Test
    void aKeyWhoseOnlyMatchIsSwitchedOffGetsItsOwnProvider() throws SQLException {
        UUID off = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(off, "openai", URL, "FALSE, FALSE", OLD));
            insert(c, new Key(key, "TEST-key", "openai", URL, OLD));
        }, c -> {
            assertEquals("TEST-key|openai|" + URL + "|true|false|no key", madeFor(c, key));
            assertEquals("false", one(c, "SELECT CAST(enabled AS text) FROM llm_provider WHERE id = '" + off + "'"));
        });
    }

    /** Also when the key inserted first is the younger one: "first" is by age. */
    @Test
    void twoKeysOfOneUnknownUrlShareOneNewProvider() throws SQLException {
        UUID younger = UUID.randomUUID();
        UUID older = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Key(younger, "TEST-a-younger", "openai", URL, NEW));
            insert(c, new Key(older, "TEST-b-older", "openai", URL + "/", OLD));
        }, c -> {
            assertEquals("TEST-b-older|openai|" + URL + "|true|false|no key", madeFor(c, older));
            assertEquals(providerOf(c, older), providerOf(c, younger));
            assertEquals("1", one(c, "SELECT count(*) FROM llm_provider"));
            assertEquals("2", one(c, "SELECT count(*) FROM harness_credential WHERE id IN ('" + younger + "', '"
                    + older + "')"), "every id is unchanged");
        });
    }

    /** The harness key screen suggested the vendor's host alone, the LLM screen the versioned path: one vendor API. */
    @Test
    void aVendorsHostAloneIsItsDefaultApi() throws SQLException {
        UUID provider = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(provider, "anthropic", "https://api.anthropic.com/v1", "TRUE, FALSE", OLD));
            insert(c, new Key(key, "TEST-key", "anthropic", "https://api.anthropic.com", OLD));
        }, c -> {
            assertEquals(provider.toString(), providerOf(c, key));
            assertEquals("https://api.openai.com/v1", one(c, "SELECT provider_base_url('openai', NULL)"));
            assertEquals("https://generativelanguage.googleapis.com/v1beta",
                    one(c, "SELECT provider_base_url('gemini', 'https://generativelanguage.googleapis.com/')"));
            assertEquals("https://api.openai.com", one(c, "SELECT provider_base_url('anthropic', 'https://api.openai.com')"),
                    "another vendor's host is a URL like any other");
        });
    }

    /** A seat pays with a subscription and an erased row holds no secret: neither needs an endpoint. */
    @Test
    void aSeatAndAnErasedRowHaveNoProvider() throws SQLException {
        UUID seat = UUID.randomUUID();
        UUID erased = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(UUID.randomUUID(), "openai", URL, "TRUE, TRUE", OLD));
            insert(c, new Key(seat, "TEST-seat", "openai", URL, OLD));
            insert(c, new Key(erased, "TEST-erased", "openai", URL, OLD));
            run(c, "UPDATE harness_credential SET auth_mode = 'SUBSCRIPTION' WHERE id = '" + seat + "'");
            run(c, "UPDATE harness_credential SET enabled = FALSE, api_key = NULL, erased_at = now() WHERE id = '"
                    + erased + "'");
        }, c -> {
            assertEquals("2", one(c, "SELECT count(*) FROM harness_credential WHERE id IN ('" + seat + "', '" + erased
                    + "') AND provider_id IS NULL"));
            assertEquals("1", one(c, "SELECT count(*) FROM llm_provider"));
        });
    }

    /** Deleting a provider frees its erased keys and is refused while a live key belongs to it. */
    @Test
    void aLiveKeyKeepsItsProviderAndAnErasedOneLetsItGo() throws SQLException {
        UUID provider = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> {
            insert(c, new Provider(provider, "openai", URL, "TRUE, TRUE", OLD));
            insert(c, new Key(key, "TEST-key", "openai", URL, OLD));
        }, c -> {
            String delete = "DELETE FROM llm_provider WHERE id = '" + provider + "'";
            assertEquals(CHECK_VIOLATION, assertThrows(SQLException.class, () -> run(c, delete)).getSQLState());
            assertEquals(CHECK_VIOLATION, assertThrows(SQLException.class, () -> insert(c,
                    new Key(UUID.randomUUID(), "TEST-homeless", "openai", URL, NEW))).getSQLState());

            run(c, "UPDATE harness_credential SET enabled = FALSE, api_key = NULL, erased_at = now()");
            run(c, delete);
            assertNull(providerOf(c, key));
        });
    }

    @Test
    void aBudgetIsPositiveAndItsResetDayIsADayOfAMonth() throws SQLException {
        inStagedSchema(c -> insert(c, new Key(UUID.randomUUID(), "TEST-key", "openai", URL, OLD)), c -> {
            assertEquals("none|1|never", one(c, "SELECT coalesce(CAST(budget_millicents AS text), 'none') || '|'"
                    + " || budget_reset_day || '|' || coalesce(CAST(key_changed_at AS text), 'never') FROM harness_credential"));
            for (String refused : new String[] {"budget_millicents = 0", "budget_reset_day = 0", "budget_reset_day = 32"}) {
                assertEquals(CHECK_VIOLATION, assertThrows(SQLException.class,
                        () -> run(c, "UPDATE harness_credential SET " + refused), refused).getSQLState());
            }
            run(c, "UPDATE harness_credential SET budget_millicents = 1, budget_reset_day = 31");
        });
    }

    /** The budget is summed each time a key is chosen, so the index holds each column that the sum reads. */
    @Test
    void theIndexOfAKeysSpendingHoldsItsCost() throws SQLException {
        inStagedSchema(c -> { }, c -> {
            String index = one(c, "SELECT indexdef FROM pg_indexes WHERE schemaname = current_schema()"
                    + " AND indexname = 'llm_charge_credential_idx'");
            assertTrue(index.contains("(credential_ref, priced_at) INCLUDE (cost_millicents)"), index);
        });
    }

    /** A round has one key, and deleting the key forgets the choice. */
    @Test
    void aRoundsKeyIsRecordedOnceAndGoesWithTheKey() throws SQLException {
        UUID key = UUID.randomUUID();
        inStagedSchema(c -> insert(c, new Key(key, "TEST-key", "openai", URL, OLD)), c -> {
            String use = "INSERT INTO review_key_use (review_id, slot, credential_id) VALUES ('TEST-review', 'TEST-slot', '"
                    + key + "')";
            run(c, use);
            assertEquals(UNIQUE_VIOLATION, assertThrows(SQLException.class, () -> run(c, use)).getSQLState());
            assertNotNull(one(c, "SELECT CAST(chosen_at AS text) FROM review_key_use"));
            run(c, "DELETE FROM harness_credential");
            assertEquals("0", one(c, "SELECT count(*) FROM review_key_use"));
        });
    }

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

    /** {@code flags} is the SQL for enabled and is_default, in that order. */
    private record Provider(UUID id, String type, String url, String flags, String createdAt) {
    }

    private record Key(UUID id, String label, String type, String url, String createdAt) {
    }

    private record Period(int resetDay, String at, String start, String next) {
    }

    private static void insert(Connection c, Provider row) throws SQLException {
        run(c, "INSERT INTO llm_provider (id, name, type, base_url, api_key, enabled, is_default, created_at) VALUES ('"
                + row.id() + "', 'TEST-provider', '" + row.type() + "', '" + row.url() + "', 'TEST-cipher', " + row.flags()
                + ", '" + row.createdAt() + "')");
    }

    private static void insert(Connection c, Key row) throws SQLException {
        run(c, "INSERT INTO harness_credential (id, label, type, base_url, api_key, created_at) VALUES ('" + row.id()
                + "', '" + row.label() + "', '" + row.type() + "', '" + row.url() + "', 'TEST-cipher', '"
                + row.createdAt() + "')");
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

    private static String providerOf(Connection c, UUID key) throws SQLException {
        return one(c, "SELECT CAST(provider_id AS text) FROM harness_credential WHERE id = '" + key + "'");
    }

    /** The key's provider as name, type, URL, enabled, default and whether it holds a key of its own. */
    private static String madeFor(Connection c, UUID key) throws SQLException {
        return one(c, "SELECT p.name || '|' || p.type || '|' || p.base_url || '|' || p.enabled || '|' || p.is_default"
                + " || '|' || coalesce(p.api_key, 'no key') FROM llm_provider p JOIN harness_credential k"
                + " ON k.provider_id = p.id WHERE k.id = '" + key + "'");
    }

    private static String one(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static void run(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private interface Step {
        void run(Connection c) throws SQLException;
    }

    private void inStagedSchema(Step seed, Step check) throws SQLException {
        String schema = "test_provider_keys_" + UUID.randomUUID().toString().replace("-", "");
        migrate(schema, "156");
        try (Connection c = dataSource.getConnection()) {
            String previous = c.getSchema();
            try {
                c.setSchema(schema);
                seed.run(c);
                migrate(schema, "157");
                check.run(c);
            } finally {
                c.setSchema(previous);
                try (Statement st = c.createStatement()) {
                    st.execute("DROP SCHEMA " + schema + " CASCADE");
                }
            }
        }
    }

    private void migrate(String schema, String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target(target).load().migrate();
    }
}
