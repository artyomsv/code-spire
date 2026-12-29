package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestHeading;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.orchestrator.work.WorkPullRequestStates.State;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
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
        assertFalse(finished.unread().contains(id), "a restart does not ask again");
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
        assertTrue(finished.unread().contains(id), "it waits, and it is not given up");
    }

    /** Only a merged pull request with its title is final. A closed one can be opened again and merged. */
    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {"open,false,TEST-old", "closed,false,TEST-old", "closed,true,null"})
    void anAnswerThatIsNotFinalIsReplaced(String state, boolean merged, String title) throws Exception {
        String id = completed();
        states.record(id, new WorkPullRequestStates.Read(NUMBER, new LandState(state, merged, null, null, HEAD, "TEST-head", "main", BASE,
                true, "clean", null, false, null, new PullRequestHeading(title, null)), states.now()));
        assertTrue(finished.unread().contains(id));
        mergedPullRequest();
        finished.readNext();
        assertTrue(shown(id).merged());
        assertEquals("TEST-title", shown(id).title());
        assertFalse(finished.unread().contains(id));
    }

    @Test
    void theChecksAreNotNeeded() throws Exception {
        String id = completed();
        mergedPullRequest();
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + HEAD + "/check-runs")).willReturn(aResponse().withStatus(403)));
        finished.readNext();
        assertEquals("TEST-title", shown(id).title());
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
}
