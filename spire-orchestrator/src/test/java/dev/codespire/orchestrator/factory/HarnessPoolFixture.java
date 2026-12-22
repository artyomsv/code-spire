package dev.codespire.orchestrator.factory;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** A pool in which only the keys of the running test are switched on. */
abstract class HarnessPoolFixture {

    @Inject
    HarnessCredentialPool pool;

    @Inject
    DataSource dataSource;

    /**
     * Only this suite's members are enabled, so a selection assertion is about what this test put in
     * the pool. Disabled rather than deleted: another suite's run rows hold their members by foreign
     * key, and a DELETE here would fail — which is the schema keeping a finished run's attribution
     * from vanishing with the key.
     */
    @BeforeEach
    void onlyOurMembers() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    /**
     * Leave no exhausted pool behind.
     *
     * <p>A test ending with one enabled, rejected member raises a global
     * {@code HARNESS_POOL_EXHAUSTED} row for every suite that runs afterwards. Nothing resets it,
     * and today every attention assertion in this codebase is a {@code hasItem} — so the first
     * strict-count assertion anyone adds goes flaky by class ordering.
     */
    @AfterEach
    void leaveNoExhaustedPool() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    UUID member(String suffix) {
        return TestPoolKeys.add("TEST-pool-" + suffix + "-" + UUID.randomUUID(), "openai", "TEST-agent-key-" + suffix);
    }

    HarnessCredentialPool.MemberView view(UUID id) {
        return pool.list().stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    HarnessCredentialPool.PoolMember chosenMember() {
        return assertInstanceOf(HarnessCredentialPool.Selection.Chosen.class, AnyKeyKind.select(pool)).member();
    }

    UUID chosen() {
        return chosenMember().id();
    }

    String column(UUID id, String name) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT " + name + " FROM harness_credential WHERE id = '" + id + "'")) {
            return rs.next() ? rs.getString(1) : "";
        } catch (SQLException e) {
            throw new IllegalStateException("read failed", e);
        }
    }

    void sql(String statement) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(statement);
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
