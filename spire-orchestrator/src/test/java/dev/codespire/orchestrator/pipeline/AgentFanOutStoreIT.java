package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.MergeReady;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Recorded;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The agent fan-out on a real database (review agents 2b, V130): opened once, its verdicts stored encrypted, its entries
 * answered once per attempt, the merge claimed once within its lease, and the row gone with its review.
 */
@QuarkusTest
class AgentFanOutStoreIT {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Inject
    AgentFanOutStore store;

    @Inject
    AgentCallStore calls;

    @Inject
    DataSource dataSource;

    @Test
    void openIsIdempotent() throws SQLException {
        String reviewId = review();
        AgentsPlanned planned = planned(reviewId, List.of());

        assertTrue(store.open(planned, AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().plusSeconds(3600)));
        assertFalse(store.open(planned, AgentFailurePolicy.FAIL_REVIEW, Instant.now().plusSeconds(3600)),
                "a redelivered plan opens nothing and keeps the policy pinned the first time");

        FanOutKey key = key(reviewId);
        assertEquals(List.of("", "security", "tests"),
                calls.undispatched(key, Instant.now()).stream().map(AgentFanOut.Entry::agent).toList());
        assertEquals(AgentFailurePolicy.POST_WHAT_FINISHED, store.held(key).orElseThrow().policy());
        assertEquals(ReviewDepth.THOROUGH, store.held(key).orElseThrow().agents().depth());
    }

    @Test
    void verdictsAreStoredEncrypted() throws SQLException {
        String reviewId = review();
        FindingVerdict verdict = new FindingVerdict("TEST-thread", "src/TEST.java", 3, FindingVerdict.Status.RESOLVED,
                "TEST-fixed");
        store.open(planned(reviewId, List.of(verdict)), AgentFailurePolicy.POST_WHAT_FINISHED,
                Instant.now().plusSeconds(3600));

        assertFalse(column(reviewId, "verdicts").contains("TEST-fixed"), "the verdicts are not stored in the clear");
        assertEquals(List.of(verdict), store.held(key(reviewId)).orElseThrow().verdicts());
    }

    @Test
    void claimMergeOnlyOnceWithinTheLease() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().plusSeconds(3600));
        Instant now = Instant.now();
        calls.answer(key, new Answer("security", 1, null, false), now);
        assertEquals(Optional.empty(), store.claimMerge(key, now), "two entries are still outstanding");
        assertEquals(Recorded.RETRYING, calls.answer(key, new Answer("tests", 1, "TEST 429", true), now));
        assertEquals(Recorded.IGNORED, calls.answer(key, new Answer("tests", 1, "TEST late", true), now),
                "an answer of an attempt already moved on is ignored");
        assertEquals(Recorded.FAILED, calls.answer(key, new Answer("tests", 2, "TEST 429 again", true), now));
        calls.fail(key, "", "refused: TEST cap");

        MergeReady merge = store.claimMerge(key, now).orElseThrow();
        assertEquals(List.of("security"), merge.answered());
        assertEquals(List.of("", "tests"), merge.failed().stream().map(AgentFanOut.Failed::agent).toList());
        assertEquals(Optional.empty(), store.claimMerge(key, now.plusSeconds(10)), "leased: sent once");
        assertTrue(store.claimMerge(key, now.plusSeconds(AgentFanOutStore.MERGE_LEASE_SECONDS + 1)).isPresent(),
                "a lapsed lease is sent again");
    }

    private static final Duration LEASE = Duration.ofSeconds(900);

    /** Review of PR #502, H-1: a dispatched, silent entry is offered a paid re-send near the deadline, never past it. */
    @Test
    void aSilentEntryIsOfferedAPaidResendOnlyBeforeTheDeadline() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        Instant deadline = Instant.now().plusSeconds(3600);
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, deadline);
        calls.markDispatched(key, "security", deadline.minusSeconds(3600));

        assertEquals(List.of(), silentAt(key, deadline.minusSeconds(121)), "the deadline is not near yet");
        assertEquals(List.of("security"), silentAt(key, deadline.minusSeconds(120)),
                "only the dispatched entry; the others were never sent");
        calls.markResent(key, "security", deadline.minusSeconds(120));
        assertEquals(List.of(), silentAt(key, deadline.minusSeconds(100)), "not again within that send's lease");
        assertEquals(List.of(), silentAt(key, deadline.plusSeconds(780)),
                "that send's lease passed, but past the deadline only the replay recovers it");
    }

    /**
     * Review of PR #502, H-1: a sent entry is replayed a lease past the deadline and again each lease while silent,
     * up to the ceiling, where it fails once its last replay had a lease to be answered.
     */
    @Test
    void aSentEntryIsReplayedEachLeaseAndFailsAtTheCeiling() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        Instant deadline = Instant.now();
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, deadline);
        calls.markDispatched(key, "security", deadline.minusSeconds(100));

        assertEquals(2, failAt(key, deadline), "the two never sent fail at the deadline");
        assertEquals(0, failAt(key, deadline.plusSeconds(1800)), "not replayed: a stored answer may still come back");
        assertEquals(List.of(), unreplayedAt(key, deadline.plusSeconds(899)), "a call may still store its answer");
        assertEquals(List.of("security"), unreplayedAt(key, deadline.plusSeconds(900)));
        calls.markReplayed(key, "security", deadline.plusSeconds(900));
        assertEquals(List.of(), unreplayedAt(key, deadline.plusSeconds(1799)), "not again within that replay's lease");
        assertEquals(List.of("security"), unreplayedAt(key, deadline.plusSeconds(1800)), "a lost replay is sent again");
        calls.markReplayed(key, "security", deadline.plusSeconds(1800));
        assertEquals(0, failAt(key, deadline.plusSeconds(2699)));
        assertEquals(List.of(), unreplayedAt(key, deadline.plusSeconds(2700)), "no replay past the ceiling");
        assertEquals(1, failAt(key, deadline.plusSeconds(2700)), "its last replay had a lease to be answered");
    }

    /** Review of PR #502, H-1: past the ceiling, a just-replayed entry waits a lease; one never replayed, one more. */
    @Test
    void theCeilingFailsOnlyAnEntryNeverReplayed() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        Instant deadline = Instant.now();
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, deadline);
        calls.markDispatched(key, "security", deadline.minusSeconds(100));
        calls.markDispatched(key, "tests", deadline.minusSeconds(100));
        calls.markReplayed(key, "tests", deadline.plusSeconds(2700)); // the first sweep back, just before the failure

        assertEquals(1, failAt(key, deadline.plusSeconds(2699)), "the combined group, never sent");
        assertEquals(0, failAt(key, deadline.plusSeconds(2700)), "tests was replayed just now; security never was");
        assertEquals(2, failAt(key, deadline.plusSeconds(3600)), "tests a lease after its replay, security a lease"
                + " past the ceiling");
    }

    private int failAt(FanOutKey key, Instant now) {
        return calls.failPastDeadline(key, new AgentFanOut.Silence(now, LEASE), AgentResults.DEADLINE_FAILURE);
    }

    private List<String> unreplayedAt(FanOutKey key, Instant now) {
        return calls.unreplayed(key, new AgentFanOut.Silence(now, LEASE)).stream().map(AgentFanOut.Entry::agent).toList();
    }

    private List<String> silentAt(FanOutKey key, Instant now) {
        return calls.silent(key, new AgentFanOut.Silence(now, LEASE)).stream().map(AgentFanOut.Entry::agent).toList();
    }

    @Test
    void aRowGoesWithItsReview() throws SQLException {
        String reviewId = review();
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().plusSeconds(3600));

        sql("DELETE FROM review_status WHERE review_id = ?", reviewId);

        assertFalse(store.isOpen(key(reviewId)));
        assertEquals(List.of(), calls.undispatched(key(reviewId), Instant.now()));
    }

    /** Review of PR #502, mole: a closed fan-out keeps its receipt, so a redelivered plan never opens it again. */
    @Test
    void aClosedFanOutIsNeverOpenedAgain() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        AgentsPlanned planned = planned(reviewId, List.of());
        store.open(planned, AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().plusSeconds(3600));
        List.of("", "security", "tests").forEach(agent -> calls.fail(key, agent, "TEST settled"));
        store.close(key);

        assertFalse(store.open(planned, AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().plusSeconds(3600)));
        assertFalse(store.isOpen(key));
        assertTrue(store.held(key).isEmpty(), "nothing to dispatch from");
        assertTrue(store.claimMerge(key, Instant.now().plusSeconds(3600)).isEmpty(), "nothing to merge again");
        assertFalse(store.keys().contains(key), "nothing for the sweep");
    }

    @Test
    void anEntryPastTheDeadlineFails() throws SQLException {
        String reviewId = review();
        FanOutKey key = key(reviewId);
        store.open(planned(reviewId, List.of()), AgentFailurePolicy.POST_WHAT_FINISHED, Instant.now().minusSeconds(1));

        assertEquals(3, calls.failPastDeadline(key, new AgentFanOut.Silence(Instant.now(), LEASE),
                AgentResults.DEADLINE_FAILURE), "never sent: they fail at the deadline");
        assertTrue(store.claimMerge(key, Instant.now()).orElseThrow().answered().isEmpty());
        store.close(key);
        assertFalse(store.isOpen(key));
    }

    private static FanOutKey key(String reviewId) {
        return new FanOutKey(reviewId, COMMIT, 2);
    }

    private static AgentsPlanned planned(String reviewId, List<FindingVerdict> verdicts) {
        return new AgentsPlanned(reviewId, 7L, COMMIT, 2, List.of("security", "tests"), true, verdicts, null,
                "TEST-context", new ReviewAgents(2, ReviewDepth.THOROUGH, 4));
    }

    private String review() throws SQLException {
        String reviewId = "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";
        sql("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, pr_state, created_at, updated_at)"
                + " VALUES (?, 'TEST-WS', 'TEST-REPO', 7, 'reviewing', 'OPEN', now(), now())", reviewId);
        return reviewId;
    }

    private void sql(String statement, String parameter) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            ps.setString(1, parameter);
            ps.executeUpdate();
        }
    }

    private String column(String reviewId, String name) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT " + name + " FROM review_agent_fanout WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }
}
