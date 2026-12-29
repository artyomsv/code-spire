package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A review's held post on a real database (V142): read back whole with no credential, only for its own commit and run,
 * replaced by a later post, gone once done, and stored encrypted.
 */
@QuarkusTest
class PostPendingStoreIT {
    @Inject HeldPosts held;

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Inject
    PostPendingStore store;

    @Inject
    DataSource dataSource;

    private final String fixtureId = "review::TEST-WS/TEST-" + UUID.randomUUID() + "#7";

    @AfterEach
    void removeTestRun() throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement posts = c.prepareStatement("DELETE FROM review_post_pending WHERE review_id = ?");
             PreparedStatement status = c.prepareStatement("DELETE FROM review_status WHERE review_id = ?")) {
            posts.setString(1, fixtureId);
            posts.executeUpdate();
            status.setString(1, fixtureId);
            status.executeUpdate();
        }
    }

    private static PostComments post(String reviewId, String runToken, String message) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null, message, null);
        return new PostComments(reviewId, ReviewIds.parse(reviewId).repo(), 7, COMMIT,
                new ReviewResult(List.of(finding), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)),
                "TEST-credential")
                .withVerdict(ReviewVerdict.APPROVE, ReviewVerdict.APPROVE, true)
                .withRunToken(runToken)
                .withVerdictLabels(true);
    }

    @Inject ReviewProjection projection;
    @Inject EncryptionService encryption;

    private PostComments start(String id) {
        projection.registerHeader(id, ReviewIds.parse(id).repo(), 7, "TEST-title", "alice", "TEST-id",
                "feature", "main", COMMIT, "https://example.test/pr/7", "github", "reviewing",
                ReviewProjection.STAGE_COMMENTS);
        return post(id, projection.runTokenOf(id).orElseThrow(), "TEST-plain-finding");
    }

    @Test
    void progressSurvivesLeaseRecoveryAndOnlyTheCurrentRevisionCanMoveIt() {
        PostComments sent = start(fixtureId);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        store.dispatched(run);
        var due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        var progress = new dev.codespire.contract.event.IntegrationEvent.PostProgress(
                fixtureId, COMMIT, run.token(), 1, 0, due);
        projection.pace(progress);
        projection.pace(progress);
        assertTrue(store.revision(run, 1));
        assertFalse(store.revision(new PostRun(fixtureId, COMMIT, "another-run"), 1));
        assertFalse(store.revision(run, Integer.MAX_VALUE));
        assertTrue(store.reached(fixtureId, COMMIT));
        assertFalse(store.reached(fixtureId, "another-head"));
        assertFalse(store.revision(run, 0));
        assertEquals(1, projection.currentAttempt(fixtureId));
        assertFalse(projection.claimDueRetries(due.minusSeconds(1)).contains(fixtureId));
        var first = claim(fixtureId, due);
        assertEquals(1, first.revision());
        var recovered = claim(fixtureId, due.plusSeconds(121));
        assertEquals(1, recovered.revision());
        assertFalse(store.current(first));
        assertTrue(store.current(recovered));
        store.dispatched(run);
        projection.pace(progress);
        assertEquals(1, store.failureAttempt(run));
        assertTrue(store.pending(run));
        assertEquals(sent.withScmCredential(null), store.heldFor(run).orElseThrow());
    }

    @Test
    void restartedSchedulerRecoversAnAcknowledgedCommandWithNoResult() {
        var post = start(fixtureId);
        var run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        var due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due, "content_creation")));
        var emitted = new java.util.ArrayList<dev.codespire.contract.command.ActionCommand>();
        for (var time : List.of(due.minusMillis(1), due, due.plusSeconds(119), due.plusSeconds(120))) {
            var scheduler = new ReviewRetryScheduler();
            scheduler.clock = java.time.Clock.fixed(time, java.time.ZoneOffset.UTC);
            scheduler.posts = store;
            scheduler.projection = new ReviewProjection() {
                @Override public List<RetryClaim> claimRuns(java.time.Instant now) {
                    return PostPendingStoreIT.this.projection.claimRuns(now).stream()
                            .filter(claim -> fixtureId.equals(claim.reviewId())).toList();
                }
            };
            scheduler.workerCredentials = new dev.codespire.orchestrator.provider.WorkerCredentials() {
                @Override public Optional<String> packForReview(String id) { return Optional.of("TEST-fresh"); }
            };
            scheduler.lifecycle = new dev.codespire.orchestrator.lifecycle.ReviewLifecycleService() {
                @Override public dev.codespire.contract.lifecycle.ReviewState currentState(String id) {
                    return new dev.codespire.contract.lifecycle.ReviewState(id, post.repo(), post.prId(),
                            dev.codespire.contract.lifecycle.ReviewState.Status.REVIEWING, COMMIT, java.util.Set.of(),
                            null, java.util.Map.of(), java.util.Set.of(), 1);
                }
            };
            scheduler.commands = new CommandsEmitter() {
                @Override public void emit(dev.codespire.contract.command.ActionCommand command) { emitted.add(command); }
            };
            scheduler.dispatchDueRetries();
            assertEquals(time.isBefore(due) ? List.of()
                    : java.util.Collections.nCopies(time.isBefore(due.plusSeconds(120)) ? 1 : 2,
                            post.withScmCredential("TEST-fresh").withDispatchRevision(1)), emitted);
        }
    }

    @Test
    void refusalCannotShortenPacingAndExhaustionRetainsTheDeadline() throws Exception {
        var post = start(fixtureId);
        var run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        var due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        projection.pace(new dev.codespire.contract.event.IntegrationEvent.PostProgress(
                fixtureId, COMMIT, run.token(), 1, 0, due));
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due.minusSeconds(30), "content_creation")));
        assertFalse(projection.claimDueRetries(due.minusMillis(1)).contains(fixtureId));
        assertEquals(2, claim(fixtureId, due).revision());
        store.dispatched(run);
        var later = due.plusSeconds(86400);
        assertTrue(store.fail(run, "TEST exhausted", new PostPendingStore.Pause(later, "content_creation")));
        assertFalse(projection.claimDueRetries(later.plusSeconds(1)).contains(fixtureId));
        try (var c = dataSource.getConnection();
             var ps = c.prepareStatement("SELECT post_wait_reason, post_resume_at FROM review_status WHERE review_id = ?")) {
            ps.setString(1, fixtureId);
            try (var rows = ps.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("content_creation", rows.getString(1));
                assertEquals(later, rows.getTimestamp(2).toInstant());
            }
        }
    }

    @Test
    void crashRollsBackProjectionWritesAndReplayRetiresOnce() throws Exception {
        var post = start(fixtureId);
        var run = PostRun.of(post);
        projection.setNote(fixtureId, "TEST partial review");
        assertTrue(store.hold(post));
        store.schedule(run, 2, new PostPendingStore.Pause(java.time.Instant.now(), "backoff"));
        store.dispatched(run);
        Runnable writes = () -> {
            projection.appendEvent(fixtureId, "result", "CommentsPosted", "TEST");
            projection.recordPosted(fixtureId, COMMIT, "review:1", run.token());
        };
        try {
            assertThrows(IllegalStateException.class, () -> store.complete(run, () -> {
                writes.run();
                throw new IllegalStateException("TEST crash");
            }));
            assertTrue(store.pending(run));
            assertEquals(0, completions());
            projection.projectCompletion(fixtureId, new dev.codespire.contract.event.DomainEvent.ReviewCompleted(
                    COMMIT, "review:1"), 1);
            assertEquals("reviewing", status());
            store.complete(run, writes);
            store.complete(run, writes);
            assertEquals(1, completions());
            assertEquals("completed", status());
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement("SELECT note FROM review_status WHERE review_id=?")) {
                ps.setString(1, fixtureId);
                try (ResultSet rows = ps.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("TEST partial review", rows.getString(1));
                }
            }
            assertTrue(store.heldFor(run).isEmpty());
        } finally {
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement("DELETE FROM review_event WHERE review_id = ?")) {
                ps.setString(1, fixtureId);
                ps.executeUpdate();
            }
        }
    }

    @Test
    void retiringAStoppedRunCannotProjectCompletionOrDeleteAnotherRun() throws Exception {
        var post = start(fixtureId);
        assertTrue(store.hold(post));
        var run = PostRun.of(post);
        store.discard(new PostRun(fixtureId, COMMIT, "TEST-older"));
        assertTrue(store.heldFor(run).isPresent());
        projection.updateStatus(fixtureId, "cancelled");
        store.discard(run);
        assertEquals("cancelled", status());
        assertTrue(store.heldFor(run).isEmpty());
        assertEquals(0, completions());
    }

    @Test
    void failedAggregateAppendRollsBackThePhaseAndKeepsItsLease() throws Exception {
        PostComments post = start(fixtureId);
        PostRun run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        assertThrows(IllegalStateException.class, () -> store.terminal(run, new PostPendingStore.Failure("failed"),
                new dev.codespire.orchestrator.lifecycle.ReviewLifecycleService() {
                    @Override public List<dev.codespire.contract.event.DomainEvent> handle(
                            String id, dev.codespire.contract.command.RecordCommand command) {
                        throw new IllegalStateException("TEST append failed");
                    }
                }));
        assertTrue(store.pending(run));
        assertTrue(store.current(claim(fixtureId, java.time.Instant.now().plusSeconds(180))));
    }

    private String status() throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT status FROM review_status WHERE review_id = ?")) {
            ps.setString(1, fixtureId);
            try (ResultSet rows = ps.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private int completions() throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM review_event WHERE review_id = ? AND type = 'CommentsPosted'")) {
            ps.setString(1, fixtureId);
            try (ResultSet rows = ps.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    @Test
    void terminalFailureRetainsEncryptedPostWithoutCredentialsOrDiff() {
        String id = fixtureId;
        PostComments sent = start(id);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        assertTrue(store.fail(run, "Posting failed"));
        assertFalse(store.pending(run));
        assertTrue(store.reached(id, COMMIT));
        assertFalse(store.schedule(run, 2, new PostPendingStore.Pause(java.time.Instant.now(), "backoff")));
        assertEquals(Optional.of(sent.withScmCredential(null)), store.heldFor(run));
        String column = stored(id).orElseThrow();
        assertTrue(held.readable(new PostRun(id, COMMIT, run.token()), column));
        assertFalse(held.readable(new PostRun(id, COMMIT, "TEST-another-run"), column));
        assertFalse(held.readable(new PostRun(id, COMMIT, run.token()), "TEST-invalid"));
        assertFalse(column.contains("TEST-plain-finding"));
        String json = encryption.decryptString(column, id);
        assertFalse(json.contains("TEST-credential"));
        assertFalse(json.contains("\"diff\""));
        assertTrue(json.contains("TEST-plain-finding"));
    }

    @Test
    void replacementRetiresOnlyItsPredecessorAndRejectsLateWrites() {
        String id = fixtureId;
        PostComments old = start(id);
        PostRun previous = PostRun.of(old);
        assertTrue(store.hold(old));
        PostComments replacement = start(id);
        PostRun current = PostRun.of(replacement);
        assertTrue(stored(id).isEmpty());
        assertTrue(store.hold(replacement));
        assertFalse(store.hold(old));
        assertFalse(store.hold(post(id, current.token(), "replay")));
        assertFalse(store.fail(previous, "late"));
        assertFalse(store.schedule(previous, 2, new PostPendingStore.Pause(java.time.Instant.now(), "backoff")));
        store.done(previous);
        assertTrue(store.heldFor(previous).isEmpty());
        assertEquals(Optional.of(replacement.withScmCredential(null)), store.heldFor(current));
        store.done(current);
        assertTrue(stored(id).isEmpty());
        assertFalse(store.hold(replacement));
    }

    @Test
    void aClaimSurvivesLostDispatchAndCannotRescheduleAReplacement() {
        String id = fixtureId;
        PostComments sent = start(id);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        store.dispatched(run);
        assertEquals(1, store.failureAttempt(run));
        java.time.Instant due = java.time.Instant.now().plusSeconds(3600);
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due, "backoff")));
        assertEquals(0, store.failureAttempt(run));
        ReviewProjection.RetryClaim first = claim(id, due.plusSeconds(1));
        assertTrue(store.current(first));
        assertEquals("pending", first.postState());
        ReviewProjection.RetryClaim recovered = claim(id, due.plusSeconds(125));
        assertFalse(store.current(first));
        assertTrue(store.current(recovered));
        start(id);
        projection.rescheduleRetry(recovered, due);
        assertFalse(store.current(recovered));
        assertFalse(projection.claimDueRetries(due.plusSeconds(300)).contains(id));
    }

    private ReviewProjection.RetryClaim claim(String id, java.time.Instant now) {
        return projection.claimRuns(now).stream().filter(row -> row.reviewId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void missingAndDamagedRowsStillBelongToPosting() throws Exception {
        String id = fixtureId;
        PostComments sent = start(id);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        replacePayload(id, "invalid");
        assertThrows(PostPendingStore.Unreadable.class, () -> store.heldFor(run));
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM review_post_pending WHERE review_id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
        assertTrue(store.pending(run));
        assertTrue(store.heldFor(run).isEmpty());
        assertFalse(store.hold(sent));
    }

    @Test
    void ciphertextOfAnotherRunWithTheSameAssociatedDataIsRejected() throws Exception {
        String id = fixtureId;
        assertTrue(store.hold(start(id)));
        String stale = stored(id).orElseThrow();
        PostComments next = start(id);
        assertTrue(store.hold(next));
        replacePayload(id, stale);
        assertThrows(PostPendingStore.Unreadable.class, () -> store.heldFor(PostRun.of(next)));
        assertTrue(store.heldFor(new PostRun(id, "other-head", next.runToken())).isEmpty());
    }

    @Test
    void noRunTokenCannotDispatch() {
        String id = fixtureId;
        assertThrows(IllegalStateException.class, () -> store.hold(start(id).withRunToken(null)));
        assertTrue(stored(id).isEmpty());
    }

    private void replacePayload(String id, String payload) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE review_post_pending SET post = ? WHERE review_id = ?")) {
            ps.setString(1, payload);
            ps.setString(2, id);
            assertEquals(1, ps.executeUpdate());
        }
    }

    private Optional<String> stored(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT post FROM review_post_pending WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
