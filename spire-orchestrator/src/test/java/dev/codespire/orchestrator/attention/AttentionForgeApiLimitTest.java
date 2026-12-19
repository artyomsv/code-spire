package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.contract.usage.ForgeApiUsageReported.Limit;
import dev.codespire.contract.usage.ForgeApiUsageReported.Refusal;
import dev.codespire.orchestrator.usage.ForgeApiUsageStore;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * That the two forge API limit rows reach the bell from the real store, through the real account directory. The
 * rows themselves are decided in {@link ForgeApiLimitAttentionRowsTest}; this holds the wiring.
 */
@QuarkusTest
class AttentionForgeApiLimitTest {

    /** A context source no provider row owns, so its label is the directory's answer for an owner that is gone. */
    private static final String SOURCE = "context|TEST-host|TEST-bell-wiring";

    @Inject
    AttentionQueries queries;

    @Inject
    ForgeApiUsageStore store;

    @Inject
    DataSource dataSource;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @AfterEach
    void removeTheRows() throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM forge_api_limit WHERE source = '" + SOURCE + "'");
            statement.executeUpdate("DELETE FROM forge_api_refusal WHERE source = '" + SOURCE + "'");
        }
    }

    private List<AttentionView> ownRows() {
        return queries.collect().stream().filter(row -> row.code().startsWith("FORGE_API_")).toList();
    }

    private void report(List<Limit> limits, List<Refusal> refusals) {
        store.store(new ForgeApiUsageReported("TEST-instance-bell", now, now.plusSeconds(60), List.of(), limits,
                refusals));
    }

    @Test
    void aBucketWithRoomRaisesNothing() {
        report(List.of(new Limit(SOURCE, "core", 5000, 4000, 1000, now.plusSeconds(600), now)), List.of());

        assertTrue(ownRows().stream().noneMatch(row -> row.subject().contains("TEST-bell-wiring")));
    }

    @Test
    void aLowBucketAndARefusalReachTheBell() {
        report(List.of(new Limit(SOURCE, "core", 5000, 10, 4990, now.plusSeconds(600), now)),
                List.of(new Refusal(SOURCE, "graphql", now, null, now.plusSeconds(600))));

        List<AttentionView> rows = ownRows().stream().filter(row -> row.subject().contains("TEST-bell-wiring")).toList();

        // By code and not by place: the bell orders its rows.
        assertEquals(Map.of(ForgeApiLimitAttentionRows.LOW, "Removed account (TEST-bell-wiring) · REST",
                ForgeApiLimitAttentionRows.LIMITED, "Removed account (TEST-bell-wiring) · GraphQL"),
                rows.stream().collect(Collectors.toMap(AttentionView::code, AttentionView::subject)));
    }
}
