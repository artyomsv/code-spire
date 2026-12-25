package dev.codespire.orchestrator.factory;

import dev.codespire.contract.llm.HarnessPolicy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** What the API keys that may pay a harness could pay now, without picking one. For a screen: a pick is a write. */
@ApplicationScoped
public class HarnessKeyHealth {

    @Inject
    DataSource dataSource;

    /** Counts the keys {@link HarnessKeys#select} would choose from. */
    public PoolHealth of(String harness) {
        try (Connection c = dataSource.getConnection()) {
            return PoolHealth.read(c, HarnessPolicy.keyKind(harness));
        } catch (SQLException e) {
            throw new IllegalStateException("The API keys of the '" + harness + "' harness could not be read", e);
        }
    }
}
