package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.command.RecordCommand.ContinueReview;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.review.checks.ChecksWaitResolver;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.checks.ReviewStartGate;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The round of Continue removes what the worker stored for the round it replaces, and nothing of any other round. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkContinuedReviewClaimsIT extends WorkReviewChecksFixture {
    private static final String ANSWER = "LLM";
    private static final String THREAD = "TEST-thread-1";
    private static final String THREAD_CLAIM = THREAD + "|followup:TEST-comment";
    private static final String TOKEN_BEFORE = "TEST-round-before";

    @Inject ReviewStartGate starts;
    @Inject ChecksWaitStore waits;
    @Inject ChecksWaitResolver resolver;

    /** For each fetch that was sent, the claims that the worker would find. */
    private final List<List<String>> found = new ArrayList<>();

    /** The review worker makes these tables; other tests of this module create the first one in the same shape. */
    @BeforeEach
    void workerTables() throws Exception {
        update("CREATE SCHEMA IF NOT EXISTS worker");
        update("CREATE TABLE IF NOT EXISTS worker.comment_idempotency (review_id text NOT NULL, commit text NOT NULL,"
                + " anchor_key text NOT NULL, comment_id text, posted_at timestamptz, created_at timestamptz DEFAULT now(),"
                + " PRIMARY KEY (review_id, commit, anchor_key))");
        update("CREATE TABLE IF NOT EXISTS worker.context_blob (context_id text PRIMARY KEY, review_id text NOT NULL)");
    }

    @AfterEach
    void removeWorkerRows() throws Exception {
        if (review == null) return;
        execute("DELETE FROM worker.comment_idempotency WHERE review_id=?", review);
        execute("DELETE FROM worker.context_blob WHERE review_id=?", review);
        execute("DELETE FROM review_restart WHERE review_id=?", review);
    }

    /** A webhook of an immediate review takes no lock, and its worker can store its context before Continue is refused. */
    @Test
    void aDeclinedContinueRemovesNothing() throws Exception {
        String id = reviewedAndApprovedAgain();
        claim(HEAD, ANSWER);
        update("INSERT INTO review_restart(review_id,head_commit,round,number,series_since,due_at,state)"
                + " VALUES (?,?,1,1,now(),now()+interval '1 hour','scheduled')", review, HEAD);
        lifecycleThen(() -> { });
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                admittedAndWorkedOn(MOVED);
                return Optional.of("TEST-packed");
            }
        }, WorkerCredentials.class);
        observer.advance(id);
        assertEquals(List.of(), found);
        assertEquals(Set.of(HEAD + "|" + ANSWER, MOVED + "|" + ANSWER), Set.copyOf(claims()));
        assertEquals(1, contexts());
        assertEquals(1, count("SELECT count(*) FROM review_restart WHERE review_id=? AND state='scheduled'", review));
    }

    @Test
    void anAcceptedContinueRemovesTheOldAnswerOfItsHeadBeforeTheWorkerIsAsked() throws Exception {
        String id = answeredAndApprovedAgain();
        lifecycleThen(() -> { });
        observer.advance(id);
        assertEquals(List.of(List.of(THREAD_CLAIM)), found);
    }

    /** The push is admitted between the append and the removal. */
    @Test
    void aRoundThatCameRightAfterContinueKeepsItsWork() throws Exception {
        String id = reviewedAndApprovedAgain();
        claim(HEAD, ANSWER);
        lifecycleThen(() -> admittedAndWorkedOn(MOVED));
        observer.advance(id);
        assertEquals(List.of(MOVED + "|" + ANSWER), claims());
        assertEquals(1, contexts());
    }

    /** The process ended after the append: the next pass removes the old answer, and only until the worker is asked. */
    @Test
    void aCrashAfterTheAppendIsCleanedUpOnceAndNeverRemovesTheRoundsOwnAnswer() throws Exception {
        String id = reviewedAndApprovedAgain();
        claim(HEAD, ANSWER);
        lifecycleThen(() -> { });
        append(HEAD, "resume-review:" + store.load(id).progress().attemptId());
        observer.advance(id);
        assertEquals(List.of(List.of()), found);

        claim(HEAD, ANSWER);
        crashBeforeTheReceipt(id);
        observer.advance(id);
        assertEquals(List.of(HEAD + "|" + ANSWER), found.getLast(), "the paid answer of this round");
        assertEquals(2, found.size());
        assertEquals(2, requestedRounds());
    }

    /** The process ended after the append, and a webhook of the same head came before the item did (artyomsv/code-spire#783). */
    @Test
    void startsOnceWithoutTheOldAnswerWhenAWebhookRecoversAStoppedContinue() throws Exception {
        String id = answeredAndApprovedAgain();
        update("UPDATE review_status SET run_token=? WHERE review_id=?", TOKEN_BEFORE, review);
        executeWith("UPDATE repository SET start_review='AFTER_CHECKS' WHERE id=?", repository);
        lifecycleThen(() -> { });
        append(HEAD, ContinueReview.TRIGGER_PREFIX + store.load(id).progress().attemptId());
        ReviewStartGate.Admission webhook = new ReviewStartGate.Admission(review,
                new RecordCommand.RequestReview(HEAD, "UPDATED", false), false);
        assertTrue(starts.admit(webhook).isEmpty());
        assertEquals(List.of(THREAD_CLAIM), claims());
        assertEquals(1, count("SELECT count(*) FROM review_status s JOIN review_checks_wait w USING (review_id)"
                + " WHERE s.review_id=? AND s.run_round=w.round AND s.run_token<>?", review, TOKEN_BEFORE), "a new token: the old review is not found");

        checks(HEAD, "success");
        gateReads(HEAD);
        waits.waitingOn(store.load(id).repositoryId(), HEAD).forEach(resolver::resolve);
        assertEquals(List.of(List.of(THREAD_CLAIM)), found, "the green checks start the round");

        claim(HEAD, ANSWER);
        assertTrue(starts.admit(webhook).isEmpty());
        observer.advance(id);
        assertEquals(2, claims().size(), "the round's own answer stays, also when the item comes back to the round");
        assertEquals(1, found.size(), "and it starts once");
    }

    /** The sweep of the waits can write the header of an admitted round before the item comes back to it. */
    @Test
    void aRoundThatStillWaitsForItsChecksHasNoAnswerOfItsOwn() throws Exception {
        String id = reviewedAndApprovedAgain();
        lifecycleThen(() -> { });
        append(HEAD, "resume-review:" + store.load(id).progress().attemptId());
        observer.advance(id);
        claim(HEAD, ANSWER);
        execute("""
                INSERT INTO review_checks_wait(review_id,repository_id,head_commit,round,untrusted,state,waiting_since,next_read_at)
                SELECT review_id,repository_id,commit_sha,run_round,false,'waiting',now(),now()+interval '1 hour'
                FROM review_status WHERE review_id=?
                """, review);
        crashBeforeTheReceipt(id);
        observer.advance(id);
        assertEquals(List.of(), claims());
    }

    /** The worker has its answer for this head and a receipt of a conversation. */
    private String answeredAndApprovedAgain() throws Exception {
        String id = reviewedAndApprovedAgain();
        claim(HEAD, ANSWER);
        claim(THREAD, "followup:TEST-comment");
        return id;
    }

    private String reviewedAndApprovedAgain() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        takenOverAndContinued(id, HEAD);
        reviewedAt(id, HEAD);
        approve(id);
        return id;
    }

    /** @param afterRequest runs right after a round was asked for, before anything else happens to it */
    private void lifecycleThen(Runnable afterRequest) {
        QuarkusMock.installMockForType(new InMemoryReviewLifecycle(state -> afterRequest.run()).using(events), ReviewLifecycleService.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                found.add(claims());
            }
        }, CommandsEmitter.class);
    }

    private void crashBeforeTheReceipt(String id) throws Exception {
        execute("DELETE FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%'", id);
    }

    private void admittedAndWorkedOn(String head) {
        append(head, "TEST-push");
        try {
            claim(head, ANSWER);
            update("INSERT INTO worker.context_blob(context_id,review_id) VALUES (?,?)", review + "@" + head, review);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void update(String sql, String... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) ps.setString(i + 1, values[i]);
            ps.executeUpdate();
        }
    }

    private void append(String head, String trigger) {
        int next = events.load(review).size();
        events.append(review, next, List.of(
                EventEnvelope.domain(review, next, review, null, new DomainEvent.ReviewRequested(head, trigger))));
    }

    private long requestedRounds() {
        return events.load(review).stream().map(EventEnvelope::payload).filter(DomainEvent.ReviewRequested.class::isInstance).count();
    }

    private void claim(String commit, String key) throws Exception {
        update("INSERT INTO worker.comment_idempotency(review_id,commit,anchor_key) VALUES (?,?,?)", review, commit, key);
    }

    private long contexts() throws Exception {
        return count("SELECT count(*) FROM worker.context_blob WHERE review_id=?", review);
    }

    private List<String> claims() {
        List<String> claims = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT commit || '|' || anchor_key FROM worker.comment_idempotency WHERE review_id=?")) {
            ps.setString(1, review);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) claims.add(rs.getString(1));
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
        return claims.stream().sorted().toList();
    }
}
