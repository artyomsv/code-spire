package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

@QuarkusTest
@TestSecurity(user = "TEST-list-viewer", roles = "spire-viewer")
class WorkItemListIT extends WorkItemListFixture {
    private static final String LIST = "/api/work-items?status=active&limit=1";
    private static final Map<String, Integer> A_COUNTS = Map.of("all", 3, "active", 2, "awaiting_input", 1);

    @Test
    void repositoryScopesPagesAndCountsBeforeStatusAndPagination() throws Exception {
        Map<String, Integer> all = baselineCounts();
        UUID otherSource = addRepository();
        String older = seed(source, 1, "active");
        String waiting = seed(source, 2, "awaiting_input");
        String newer = seed(source, 3, "active");
        UUID emptyRepository = sources.get(otherSource).orElseThrow().repositoryId();
        page(LIST + "&repo=" + emptyRepository, 0, Map.of("all", 0)).body("items", equalTo(List.of()));
        String other = seed(otherSource, 4, "active");

        String scoped = LIST + "&repo=" + repository;
        page(scoped, 2, A_COUNTS).body("items.id", equalTo(List.of(newer)));
        page(scoped + "&offset=1", 2, A_COUNTS).body("items.id", equalTo(List.of(older)));
        String items = "/api/work-items?repo=" + repository;
        page(items + "&status=suspended", 0, A_COUNTS).body("items", equalTo(List.of()));
        page(items + "&status=active,awaiting_input", 3, A_COUNTS)
                .body("items.id", equalTo(List.of(newer, waiting, older)));
        page(items, 3, A_COUNTS).body("items.id", equalTo(List.of(newer, waiting, older)));
        page(LIST + "&repo=TEST-unknown", 0, Map.of("all", 0)).body("items", equalTo(List.of()));
        page(LIST + "&repo=" + UUID.randomUUID(), 0, Map.of("all", 0)).body("items", equalTo(List.of()));

        assertUnrestricted(all, List.of(other, newer, older));
    }

    /** An item can have hundreds of events, so a row reads the newest one alone: an older one that nobody can read does not matter. */
    @Test
    void aRowIsMadeFromTheNewestEventAlone() throws Exception {
        String id = seed(source, 1, "active");
        executeWith("""
                INSERT INTO event_log (event_id, stream_id, sequence, event_type, event_version, payload, key_id, actor, occurred_at)
                SELECT ?, stream_id, 1, event_type, event_version, payload, key_id, actor, occurred_at
                  FROM event_log WHERE stream_id = ? AND sequence = 0
                """, UUID.randomUUID(), id);
        executeWith("UPDATE event_log SET payload = decode('00', 'hex') WHERE stream_id = ? AND sequence = 0", id);

        page("/api/work-items?repo=" + repository, 1, Map.of("all", 1, "active", 1))
                .body("items.id", equalTo(List.of(id))).body("items[0].reason", equalTo("TEST-list"))
                .body("items[0].revision", equalTo(2)).body("items[0].events", equalTo(List.of()));
        given().contentType("application/json").body(Map.of("q", "TEST-1", "repo", repository.toString())).post("/api/work-items/search")
                .then().statusCode(200).body("items.id", equalTo(List.of(id))).body("items[0].reason", equalTo("TEST-list"))
                .body("items[0].revision", equalTo(2));
    }

    /** Where the projection says an item waits. */
    private record Wait(String mode, String phase, String reason) {
    }

    /** What each row counts as is written out here, so a wrong rule in the list cannot also be the expectation. */
    @Test
    void theStepsTheFactoryTakesByItselfCountAsPreparing() throws Exception {
        Map<String, Integer> all = baselineCounts();
        awaiting(1, new Wait("composed", "spec", "specification_required"));
        awaiting(2, new Wait("generated", "spec", "specification_to_write"));
        awaiting(3, new Wait("generated", "plan", "plan_to_write"));
        awaiting(4, new Wait("generated", "plan", "plan_invalid"));
        awaiting(5, new Wait("generated", "spec", "specification_required"));

        String items = "/api/work-items?repo=" + repository;
        page(items, 5, Map.of("all", 5, "preparing", 3, "awaiting_input", 2));
        page(items + "&status=preparing", 3, Map.of("all", 5, "preparing", 3, "awaiting_input", 2));
        all.merge("all", 5, Integer::sum);
        all.merge("preparing", 3, Integer::sum);
        all.merge("awaiting_input", 2, Integer::sum);
        page("/api/work-items?status=preparing&limit=1", all.get("preparing"), all);
    }

    private void awaiting(int number, Wait wait) throws SQLException {
        String id = seed(source, number, "awaiting_input");
        executeWith("UPDATE work_item SET preparation_mode = ?, phase = ?, reason = ? WHERE id = ?",
                wait.mode(), wait.phase(), wait.reason(), id);
    }

    /** {@code UUID.fromString} reads a key without its leading zeros; the API never issues that spelling. */
    @Test
    void aShortenedRepositoryKeyMatchesNothing() throws Exception {
        UUID otherSource = addRepository();
        String item = seed(otherSource, 1, "active");
        String key = sources.get(otherSource).orElseThrow().repositoryId().toString();
        String shortened = key.substring(4);

        page(LIST + "&repo=" + key, 1, Map.of("all", 1, "active", 1)).body("items.id", equalTo(List.of(item)));
        page(LIST + "&repo=" + shortened, 0, Map.of("all", 0)).body("items", equalTo(List.of()));
    }

    private void assertUnrestricted(Map<String, Integer> all, List<String> expected) {
        all.merge("active", 3, Integer::sum);
        all.merge("awaiting_input", 1, Integer::sum);
        all.merge("all", 4, Integer::sum);
        for (String url : List.of(LIST, LIST + "&repo=")) {
            for (int offset = 0; offset < expected.size(); offset++) {
                page(url + "&offset=" + offset, all.get("active"), all)
                        .body("items.id", equalTo(List.of(expected.get(offset))));
            }
        }
    }

    /** Rows other tests left behind. What this class adds to them is always counted by hand. */
    private Map<String, Integer> baselineCounts() throws SQLException {
        Map<String, Integer> counts = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT " + WorkItemListQuery.LIST_STATUS + ", count(*) FROM work_item WHERE NOT left_out GROUP BY 1");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) counts.put(rows.getString(1), rows.getInt(2));
        }
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        counts.put("all", total - counts.getOrDefault("not_eligible", 0));
        return counts;
    }
}
