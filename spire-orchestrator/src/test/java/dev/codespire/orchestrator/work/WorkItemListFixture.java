package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.restassured.response.ValidatableResponse;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/** Items of the list, each with one stored event, and a second repository. */
abstract class WorkItemListFixture extends WorkFixture {
    ValidatableResponse page(String url, int total, Map<String, Integer> counts) {
        return given().get(url).then().statusCode(200)
                .body("total", equalTo(total)).body("counts", equalTo(counts));
    }

    UUID addRepository() throws SQLException {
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

    /** An item with no label that a policy names, updated after every item with a lower number. */
    String seed(UUID sourceId, int number, String status) throws SQLException {
        WorkSourceRegistry.Source tracker = sources.get(sourceId).orElseThrow();
        WorkIssueRef ref = new WorkIssueRef(tracker.type(), tracker.origin(), tracker.projectId(), "TEST-" + number);
        WorkIssueLocation location = new WorkIssueLocation(ref, ref.issueId(),
                URI.create(tracker.origin() + "/" + tracker.scope() + "/issues/" + number));
        String id = WorkItemIds.of(tracker.scm(), tracker.forgeOrigin(), tracker.repository(), ref);
        extraItems.add(id);
        WorkItemEvent item = new WorkItemEvent(id, sourceId, tracker.repositoryId(), location, 1, 1, null,
                Map.of(), WorkItemTransitions.authority(tracker),
                new WorkPolicy.Selection(null, Map.of(), List.of(), "TEST-list", List.of(), null), "spec", status, "TEST-list");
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
