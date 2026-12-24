package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.provider.ProviderRegistry;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One statement reads the switch, the build setup, the internet setting and both accounts, over real rows. */
@QuarkusTest
class FixSetupsTest {

    private static final String ORIGIN = "https://fix-setups.example.test";

    @Inject
    FixSetups setups;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    ProviderRegistry providers;

    @Inject
    DataSource dataSource;

    private UUID factory;
    private UUID reviewer;
    private UUID repository;

    @BeforeEach
    void aRepositoryWithBothAccounts() {
        factory = account("FACTORY");
        reviewer = account("REVIEWER");
        repository = repository("TEST-repo", reviewer, factory);
    }

    @AfterEach
    void cleanUp() throws SQLException {
        for (String table : List.of("repository_account", "repository_build_defaults")) {
            execute("DELETE FROM " + table + " WHERE repository_id IN (SELECT id FROM repository WHERE forge_origin = ?)", ORIGIN);
        }
        execute("DELETE FROM repository WHERE forge_origin = ?", ORIGIN);
        execute("DELETE FROM scm_provider WHERE id = ?", factory);
        execute("DELETE FROM scm_provider WHERE id = ?", reviewer);
    }

    private UUID account(String role) {
        return UUID.fromString(providers.create(new ProviderInput("TEST-fix-" + role, "gitlab", ORIGIN, "bearer", null,
                "TEST-secret", "TEST-id-" + role, true, List.of(), "TEST-login-" + role, null, role)).id());
    }

    private UUID repository(String slug, UUID reviewerAccount, UUID factoryAccount) {
        return repositories.create(new RepositoryInput("gitlab", ORIGIN, "TEST-fix-setups", slug, true, reviewerAccount,
                factoryAccount)).id();
    }

    private void execute(String sql, Object value) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, value);
            ps.executeUpdate();
        }
    }

    private FixSetup read() {
        return setups.find(repository).orElseThrow();
    }

    @Test
    void everythingIsReadTogether() throws SQLException {
        execute("INSERT INTO repository_fix_settings(repository_id, enabled, updated_by) VALUES (?, TRUE, 'TEST-operator')", repository);
        execute("INSERT INTO repository_build_defaults(repository_id, base_branch, harness, model, effort, pay_with, toolchain, updated_by)"
                + " VALUES (?, 'main', 'codex', 'TEST-model', 'high', 'SUBSCRIPTION', 'test-java', 'TEST-operator')", repository);
        execute("INSERT INTO repository_agent_internet(repository_id, mode, hosts, updated_by)"
                + " VALUES (?, 'hosts', ARRAY['files.example.test'], 'TEST-operator')", repository);

        FixSetup found = read();

        assertEquals(new FixSetup.Repository(repository, "TEST-fix-setups/TEST-repo", "gitlab", ORIGIN, true), found.repository());
        assertTrue(found.switchedOn());
        assertTrue(found.build().set());
        assertEquals(new RunFunding.Choice("codex", "TEST-model", "high", true, "test-java"), FixReadiness.choiceOf(found.build()));
        assertEquals(PayWith.SUBSCRIPTION, found.build().payWith());
        assertEquals(new AgentInternet(AgentInternet.Mode.HOSTS, List.of("files.example.test")), found.internet());
        assertEquals(new FixSetup.Account(true, "TEST-login-FACTORY", "TEST-id-FACTORY"), found.factory());
        assertEquals(new FixSetup.Account(true, "TEST-login-REVIEWER", "TEST-id-REVIEWER"), found.reviewer());
    }

    @Test
    void aRepositoryWithNoRowsIsOffWithNoSetupAndNoAccounts() {
        repository = repository("TEST-bare", null, null);

        FixSetup found = read();

        assertFalse(found.switchedOn());
        assertFalse(found.build().set());
        assertNull(found.internet());
        assertNull(found.factory());
        assertNull(found.reviewer());
        assertEquals(Optional.empty(), setups.find(UUID.randomUUID()));
    }

    /** What {@code RepositoryAccounts.resolve} refuses is not usable here, each cause alone. */
    @Test
    void anAccountThatDoesNotResolveIsNotUsable() throws SQLException {
        for (String change : List.of("enabled = FALSE", "type = 'github'", "base_url = 'https://other.example.test'",
                "base_url = 'TEST not an address'")) {
            execute("UPDATE scm_provider SET " + change + " WHERE id = ?", factory);
            assertFalse(read().factory().usable(), change);
            assertTrue(read().reviewer().usable(), change);
            execute("UPDATE scm_provider SET enabled = TRUE, type = 'gitlab', base_url = '" + ORIGIN + "' WHERE id = ?", factory);
        }
        assertTrue(read().factory().usable());
    }
}
