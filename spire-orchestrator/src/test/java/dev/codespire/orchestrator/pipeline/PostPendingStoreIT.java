package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A review's held post on a real database (V142): read back whole with no credential, only for its own commit and run,
 * replaced by a later post, gone once done, and stored encrypted.
 */
@QuarkusTest
class PostPendingStoreIT extends PostStoreFixture {
    @Test
    void projectedCancellationRetiresTheHoldEvenWithoutADueRetry() {
        PostComments sent = start(fixtureId);
        assertTrue(store.hold(sent));
        projection.updateStatus(fixtureId, "cancelled");
        projection.clearScheduledRetry(fixtureId);
        assertFalse(projection.claimDueRetries(java.time.Instant.now()).contains(fixtureId));
        assertTrue(stored(fixtureId).isEmpty());
        assertFalse(store.reached(fixtureId, COMMIT));
    }

    @Test
    void closedPullRequestRetiresPendingPostBeforeItsLeaseExpires() {
        assertTrue(store.hold(start(fixtureId)));
        projection.setPrState(fixtureId, "CLOSED");
        assertFalse(projection.claimDueRetries(java.time.Instant.now()).contains(fixtureId));
        assertTrue(stored(fixtureId).isEmpty());
        assertFalse(store.reached(fixtureId, COMMIT));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void refreshingAnOlderCommitKeepsTheCurrentPostAndRetryDeadline(boolean observeOnly) {
        PostComments post = start(fixtureId);
        PostRun run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        java.time.Instant due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due, "content_creation")));
        String encrypted = stored(fixtureId).orElseThrow();

        String older = "abcdef0123456789abcdef0123456789abcdef01";
        if (observeOnly) {
            projection.registerHeader(fixtureId, post.repo(), post.prId(), "TEST-updated", "alice", "TEST-id",
                    "feature", "main", older, "https://example.test/pr/7", "github", "observed",
                    ReviewProjection.STAGE_RECEIVED);
        } else {
            projection.refreshHeader(fixtureId, post.repo(), post.prId(), "TEST-updated", "alice", "TEST-id",
                    "feature", "main", older, "https://example.test/pr/7", "github");
        }

        assertEquals(encrypted, stored(fixtureId).orElseThrow());
        assertFalse(projection.claimDueRetries(due.minusMillis(1)).contains(fixtureId));
        ReviewProjection.RetryClaim retry = claim(fixtureId, due);
        assertEquals(COMMIT, retry.commit());
        assertEquals(run.token(), retry.token());
        assertEquals("pending", retry.postState());
        assertEquals(1, retry.revision());
        assertTrue(store.current(retry));
    }

    @Test
    void progressSurvivesLeaseRecoveryAndOnlyTheCurrentRevisionCanMoveIt() {
        PostComments sent = start(fixtureId);
        PostRun run = PostRun.of(sent);
        assertTrue(store.hold(sent));
        store.dispatched(run);
        java.time.Instant due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        dev.codespire.contract.event.IntegrationEvent.PostProgress progress = new dev.codespire.contract.event.IntegrationEvent.PostProgress(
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
        ReviewProjection.RetryClaim first = claim(fixtureId, due);
        assertEquals(1, first.revision());
        ReviewProjection.RetryClaim recovered = claim(fixtureId, due.plusSeconds(121));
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
        PostComments post = start(fixtureId);
        PostRun run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        java.time.Instant due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due, "content_creation")));
        List<dev.codespire.contract.command.ActionCommand> emitted = new java.util.ArrayList<dev.codespire.contract.command.ActionCommand>();
        for (java.time.Instant time : List.of(due.minusMillis(1), due, due.plusSeconds(119), due.plusSeconds(120))) {
            ReviewRetryScheduler scheduler = new ReviewRetryScheduler();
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
        PostComments post = start(fixtureId);
        PostRun run = PostRun.of(post);
        assertTrue(store.hold(post));
        store.dispatched(run);
        java.time.Instant due = java.time.Instant.parse("2099-12-24T12:01:00Z");
        projection.pace(new dev.codespire.contract.event.IntegrationEvent.PostProgress(
                fixtureId, COMMIT, run.token(), 1, 0, due));
        assertTrue(store.schedule(run, 2, new PostPendingStore.Pause(due.minusSeconds(30), "content_creation")));
        assertFalse(projection.claimDueRetries(due.minusMillis(1)).contains(fixtureId));
        assertEquals(2, claim(fixtureId, due).revision());
        store.dispatched(run);
        java.time.Instant later = due.plusSeconds(86400);
        assertTrue(store.fail(run, "TEST exhausted", new PostPendingStore.Pause(later, "content_creation")));
        assertFalse(projection.claimDueRetries(later.plusSeconds(1)).contains(fixtureId));
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT post_wait_reason, post_resume_at FROM review_status WHERE review_id = ?")) {
            ps.setString(1, fixtureId);
            try (ResultSet rows = ps.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("content_creation", rows.getString(1));
                assertEquals(later, rows.getTimestamp(2).toInstant());
            }
        }
    }

    @Test
    void crashRollsBackProjectionWritesAndReplayRetiresOnce() throws Exception {
        PostComments post = start(fixtureId);
        PostRun run = PostRun.of(post);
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
        PostComments post = start(fixtureId);
        assertTrue(store.hold(post));
        PostRun run = PostRun.of(post);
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

}
