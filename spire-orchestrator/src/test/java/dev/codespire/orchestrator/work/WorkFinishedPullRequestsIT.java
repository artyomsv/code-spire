package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.orchestrator.work.WorkPullRequestStates.State;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pull request of a completed item is read once more for its page (V199). GitHub is the fixture's WireMock. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkFinishedPullRequestsIT extends WorkLandFixture {
    private static final long NUMBER = 901;
    @Inject WorkPullRequestWatch watch;
    @Inject WorkFinishedPullRequests finished;
    @Inject WorkPullRequestStates states;
    @Inject DataSource database;

    /** A completed item of which no read is kept. */
    private String completed() throws Exception {
        String id = atLandGate();
        branchAt(HEAD, 204);
        mergedBy("900123");
        watch.check();
        landed(id);
        update("DELETE FROM work_pull_request_state WHERE work_item_id = ?", id);
        return id;
    }

    private void mergedPullRequest() throws Exception {
        ObjectNode pull = (ObjectNode) mapper.readTree(pullJson("closed", true, HEAD, "unknown", "900123"));
        pull.put("title", "TEST-title").put("merged_at", "1970-01-01T00:00:00Z");
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull.toString())));
    }

    private void update(String sql, String id) throws SQLException {
        try (Connection c = database.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }

    private State shown(String id) {
        return resource.get(id).pullRequestState();
    }

    @Test
    void aCompletedItemIsReadOnceAndNotChanged() throws Exception {
        String id = completed();
        mergedPullRequest();
        int facts = store.history(id).size();
        int before = pullReads();
        finished.readNext();
        assertEquals(before + 1, pullReads());
        assertTrue(shown(id).merged());
        assertEquals("TEST-title", shown(id).title());
        assertEquals(Instant.EPOCH, shown(id).mergedAt());
        assertFalse(finished.unread(Set.of()).contains(id), "a restart does not ask again");
        finished.readNext();
        assertEquals(before + 1, pullReads());
        assertEquals(facts, store.history(id).size(), "the read is for the page only");
    }

    @Test
    void aRefusedReadIsNotRepeatedAtTheNextPass() throws Exception {
        String id = completed();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(404)));
        int before = pullReads();
        finished.readNext();
        finished.readNext();
        assertEquals(before + 1, pullReads());
        assertNull(shown(id));
        assertTrue(finished.unread(Set.of()).contains(id), "it waits, and it is not given up");
    }

    @Test
    void aReadThatStillSaysOpenIsReplaced() throws Exception {
        String id = completed();
        states.record(id, new WorkPullRequestStates.Read(NUMBER, new LandState("open", false, null, null, HEAD, "TEST-head", "main", BASE,
                true, "clean", null, false), states.now()));
        mergedPullRequest();
        finished.readNext();
        assertTrue(shown(id).merged());
    }

    @Test
    void theTitleIsStoredEncryptedAndOneThatCannotBeOpenedLeavesTheNumber() throws Exception {
        String id = completed();
        mergedPullRequest();
        finished.readNext();
        assertFalse(new String(storedTitle(id), StandardCharsets.UTF_8).contains("TEST-title"));
        update("UPDATE work_pull_request_state SET title = '\\x00' WHERE work_item_id = ?", id);
        assertNull(shown(id).title());
        assertEquals(NUMBER, shown(id).number());
    }

    private byte[] storedTitle(String id) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT title FROM work_pull_request_state WHERE work_item_id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getBytes(1);
            }
        }
    }

    @Test
    void onePassReadsAFewItemsOnly() throws Exception {
        String id = completed();
        update("INSERT INTO work_item SELECT (jsonb_populate_record(w, jsonb_build_object('id', w.id || '-TEST-' || n,"
                + " 'issue_id', w.issue_id || '-TEST-' || n, 'issue_key', w.issue_key || '-TEST-' || n))).*"
                + " FROM work_item w, generate_series(1, 6) n WHERE w.id = ?", id);
        try {
            List<String> pass = finished.unread(Set.of());
            assertEquals(WorkFinishedPullRequests.BATCH, pass.size());
            assertFalse(finished.unread(Set.copyOf(pass)).stream().anyMatch(pass::contains), "the next pass goes on");
        } finally {
            update("DELETE FROM work_item WHERE id LIKE ? || '-TEST-%'", id);
        }
    }
}
