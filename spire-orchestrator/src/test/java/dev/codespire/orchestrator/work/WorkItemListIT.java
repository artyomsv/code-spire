package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.response.ValidatableResponse;
import java.net.URI;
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
class WorkItemListIT extends WorkFixture {
    private static final String LIST = "/api/work-items?status=active&limit=1";
    private static final Map<String, Integer> A_COUNTS = Map.of("active", 2, "awaiting_input", 1);

    @Test
    void repositoryScopesPagesAndCountsBeforeStatusAndPagination() throws Exception {
        Map<String, Integer> all = baselineCounts();
        UUID otherSource = addRepository();
        String older = seed(source, 1, "active");
        String waiting = seed(source, 2, "awaiting_input");
        String newer = seed(source, 3, "active");
        UUID emptyRepository = sources.get(otherSource).orElseThrow().repositoryId();
        page(LIST + "&repo=" + emptyRepository, 0, Map.of()).body("items", equalTo(List.of()));
        String other = seed(otherSource, 4, "active");

        String scoped = LIST + "&repo=" + repository;
        page(scoped, 2, A_COUNTS).body("items.id", equalTo(List.of(newer)));
        page(scoped + "&offset=1", 2, A_COUNTS).body("items.id", equalTo(List.of(older)));
        String items = "/api/work-items?repo=" + repository;
        page(items + "&status=suspended", 0, A_COUNTS).body("items", equalTo(List.of()));
        page(items + "&status=active,awaiting_input", 3, A_COUNTS)
                .body("items.id", equalTo(List.of(newer, waiting, older)));
        page(items, 3, A_COUNTS).body("items.id", equalTo(List.of(newer, waiting, older)));
        page(LIST + "&repo=TEST-unknown", 0, Map.of()).body("items", equalTo(List.of()));
        page(LIST + "&repo=" + UUID.randomUUID(), 0, Map.of()).body("items", equalTo(List.of()));

        assertUnrestricted(all, List.of(other, newer, older));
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
        page(items, 5, Map.of("preparing", 3, "awaiting_input", 2));
        page(items + "&status=preparing", 3, Map.of("preparing", 3, "awaiting_input", 2));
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

        page(LIST + "&repo=" + key, 1, Map.of("active", 1)).body("items.id", equalTo(List.of(item)));
        page(LIST + "&repo=" + shortened, 0, Map.of()).body("items", equalTo(List.of()));
    }

    private void assertUnrestricted(Map<String, Integer> all, List<String> expected) {
        all.merge("active", 3, Integer::sum);
        all.merge("awaiting_input", 1, Integer::sum);
        for (String url : List.of(LIST, LIST + "&repo=")) {
            for (int offset = 0; offset < expected.size(); offset++) {
                page(url + "&offset=" + offset, all.get("active"), all)
                        .body("items.id", equalTo(List.of(expected.get(offset))));
            }
        }
    }

    private ValidatableResponse page(String url, int total, Map<String, Integer> counts) {
        return given().get(url).then().statusCode(200)
                .body("total", equalTo(total)).body("counts", equalTo(counts));
    }

    /** Rows other tests left behind. What this class adds to them is always counted by hand. */
    private Map<String, Integer> baselineCounts() throws SQLException {
        Map<String, Integer> counts = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT " + WorkItemListQuery.LIST_STATUS + ", count(*) FROM work_item GROUP BY 1");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) counts.put(rows.getString(1), rows.getInt(2));
        }
        return counts;
    }

    private UUID addRepository() throws SQLException {
        // The leading zeros let a test drop them from the key.
        UUID other = UUID.fromString("0000" + UUID.randomUUID().toString().substring(4));
        UUID otherSource = UUID.randomUUID();
        extraRepositories.add(other);
        executeWith("""
                INSERT INTO repository (id, scm_type, forge_origin, workspace, slug, enabled)
                SELECT ?, scm_type, forge_origin, workspace, slug || '-other', enabled FROM repository WHERE id = ?
                """, other, repository);
        executeWith("""
                INSERT INTO work_source (id, name, type, origin, external_project_id, external_scope,
                                         repository_id, account_id, enabled)
                SELECT ?, 'TEST-other', type, origin, '20002', external_scope || '-other', ?, account_id, false
                FROM work_source WHERE id = ?
                """, otherSource, other, source);
        return otherSource;
    }

    private String seed(UUID sourceId, int number, String status) throws SQLException {
        WorkSourceRegistry.Source tracker = sources.get(sourceId).orElseThrow();
        WorkIssueRef ref = new WorkIssueRef(tracker.type(), tracker.origin(), tracker.projectId(), "TEST-" + number);
        WorkIssueLocation location = new WorkIssueLocation(ref, ref.issueId(),
                URI.create(tracker.origin() + "/" + tracker.scope() + "/issues/" + number));
        String id = WorkItemIds.of(tracker.scm(), tracker.forgeOrigin(), tracker.repository(), ref);
        extraItems.add(id);
        WorkPolicy.Selection policy = new WorkPolicy.Selection(null, Map.of(), List.of(), "TEST-list", List.of(), null);
        WorkItemEvent item = new WorkItemEvent(id, sourceId, tracker.repositoryId(), location, 1, 1, null,
                Map.of(), WorkItemTransitions.authority(tracker), policy, "spec", status, "TEST-list");
        QuarkusTransaction.requiringNew().run(() -> append(item));
        // Put the four fixtures ahead of any baseline rows without depending on clock resolution.
        executeWith("UPDATE work_item SET updated_at = TIMESTAMPTZ '2100-01-01 00:00:00+00' + ? * INTERVAL '1 second' WHERE id = ?",
                number, id);
        return id;
    }

    private void append(WorkItemEvent item) {
        try (Connection connection = dataSource.getConnection()) {
            store.appendDecision(connection, List.of(), item, "TEST-list-" + item.workItemId());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
