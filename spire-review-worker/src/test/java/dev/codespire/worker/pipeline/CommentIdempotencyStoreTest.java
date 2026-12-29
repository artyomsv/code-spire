package dev.codespire.worker.pipeline;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The "never post twice, never silently lose" store (ADR-013 + review finding
 * H1): posted rows are final and reusable; crashed claims (NULL posted_ref)
 * are reclaimable.
 */
@QuarkusTest
class CommentIdempotencyStoreTest {

    @Inject
    CommentIdempotencyStore store;

    @Inject javax.sql.DataSource source;

    @Test
    void partCheckpointsAreExclusiveEncryptedAndSurviveAnOwnerCrash() throws Exception {
        ReviewPartStore parts = store.parts();
        ReviewPartStore.Key key = new ReviewPartStore.Key(reviewId(), "abc", "first", 1);
        String membership = "TEST-private-finding";
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () ->
                parts.exclusive(key, () -> {
                    org.junit.jupiter.api.Assertions.assertThrows(ReviewPartStore.Busy.class,
                            () -> store.parts().exclusive(key, () -> "concurrent writer"));
                    parts.save(key, membership);
                    throw new IllegalStateException("TEST interrupted");
                }));
        assertEquals(membership, store.parts().exclusive(key, () -> store.parts().load(key)));
        assertNull(parts.load(new ReviewPartStore.Key(key.reviewId(), "abc", "second", 1)));
        assertNull(parts.load(new ReviewPartStore.Key(key.reviewId(), "abc", "first", 2)));
        assertTrue(store.postedFor(key.reviewId(), key.head()).isEmpty());
        try (java.sql.Connection c = source.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement("SELECT receipt FROM review_part WHERE review_id = ?")) {
            ps.setString(1, key.reviewId());
            try (java.sql.ResultSet rows = ps.executeQuery()) {
                assertTrue(rows.next());
                assertFalse(rows.getString(1).contains(membership));
            }
        }
    }

    private String reviewId() {
        return "review::sandbox/idempotency#" + UUID.randomUUID();
    }

    @Test
    void postedSlotIsNeverReclaimedAndReturnsItsRef() {
        String reviewId = reviewId();
        assertInstanceOf(CommentIdempotencyStore.Claim.Post.class,
                store.claim(reviewId, "abc", "SUMMARY"));
        store.markPosted(reviewId, "abc", "SUMMARY", "c-991");

        var second = store.claim(reviewId, "abc", "SUMMARY");
        var already = assertInstanceOf(CommentIdempotencyStore.Claim.AlreadyPosted.class, second);
        assertEquals("c-991", already.postedRef());
    }

    @Test
    void crashedClaimIsReclaimable() {
        String reviewId = reviewId();
        // first attempt claims but "crashes" before markPosted
        assertInstanceOf(CommentIdempotencyStore.Claim.Post.class,
                store.claim(reviewId, "abc", "src/A.java:7:NEW"));
        // the retry must be allowed to post rather than silently losing the comment
        assertInstanceOf(CommentIdempotencyStore.Claim.Post.class,
                store.claim(reviewId, "abc", "src/A.java:7:NEW"));
    }

    @Test
    void postedForReconstructsOnlySuccessfulPosts() {
        String reviewId = reviewId();
        store.claim(reviewId, "abc", "SUMMARY");
        store.markPosted(reviewId, "abc", "SUMMARY", "c-1");
        store.claim(reviewId, "abc", "src/A.java:7:NEW");   // never marked posted
        store.claim(reviewId, "abc", "src/B.java:3:NEW");
        store.markPosted(reviewId, "abc", "src/B.java:3:NEW", "c-2");

        Map<String, String> posted = store.postedFor(reviewId, "abc");
        assertEquals(Map.of("SUMMARY", "c-1", "src/B.java:3:NEW", "c-2"), posted);
    }

    @Test
    void theRecordedRefSurvivesReconstruction() {
        // An inline slot records the THREAD a reply will arrive under — a comment id on GitHub and
        // Bitbucket, a discussion id on GitLab. The store keeps whatever the adapter handed it and
        // nothing here needs to know which kind it is; that is the point.
        String reviewId = reviewId();
        store.claim(reviewId, "abc", "src/A.java:1:NEW");
        store.markPosted(reviewId, "abc", "src/A.java:1:NEW", "discussion-1");

        assertEquals("discussion-1", store.postedFor(reviewId, "abc").get("src/A.java:1:NEW"));
        assertInstanceOf(CommentIdempotencyStore.Claim.AlreadyPosted.class,
                store.claim(reviewId, "abc", "src/A.java:1:NEW"));
    }

    @Test
    void slotsAreScopedPerCommit() {
        String reviewId = reviewId();
        store.claim(reviewId, "abc", "SUMMARY");
        store.markPosted(reviewId, "abc", "SUMMARY", "c-1");
        // a forced re-review of a NEW commit gets fresh slots
        assertInstanceOf(CommentIdempotencyStore.Claim.Post.class,
                store.claim(reviewId, "def", "SUMMARY"));
    }

    // --- leased claims: one live handler per separate review agent (review agents 2b, review of PR #502) ---

    private static final Duration CALL = Duration.ofMinutes(15);

    @Test
    void aLiveAgentLeaseExcludesASecondHandler() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:security#1");

        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, CALL, 1));
        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, CALL, 1),
                "a second delivery while the first call runs must not pay for another");
    }

    /** Review of PR #502: the dead handler's request may have been paid, so its attempt is settled, never won again. */
    @Test
    void anExpiredLeaseOfTheSameAttemptIsSettledNotWon() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:combined#1");
        store.claimLeased(slot, Duration.ZERO, 1); // a handler that died mid-call

        var lapsed = assertInstanceOf(CommentIdempotencyStore.Leased.Lapsed.class,
                store.claimLeased(slot, Duration.ZERO, 1), "once the lease passed, a later copy settles the attempt");
        assertEquals(AgentClaims.encode(AgentClaims.unknownOutcome(1)), lapsed.postedRef());
        var replayed = assertInstanceOf(CommentIdempotencyStore.Leased.Posted.class,
                store.claimLeased(slot, Duration.ZERO, 1), "settled once: the next copy replays it");
        assertEquals(lapsed.postedRef(), replayed.postedRef());
    }

    /** Beaver's H-4 on the real store: a slow owner's late answer never overwrites the claim a copy settled. */
    @Test
    void aSettledClaimIsNeverOverwrittenByItsLateOwner() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:slow#1");
        store.claimLeased(slot, Duration.ZERO, 1); // a handler that is slow, not dead
        store.claimLeased(slot, Duration.ZERO, 1); // a copy after the lease settles it

        assertFalse(store.storeOwned(slot, 1, "TEST-late-answer"));
        assertEquals(AgentClaims.encode(AgentClaims.unknownOutcome(1)), store.outcome(slot, 1), "the settled failure");
    }

    /** An owner keeps its outcome on its own live claim; an older attempt never writes on a newer attempt's claim. */
    @Test
    void onlyTheOwningAttemptStoresOnItsLiveClaim() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:own#1");
        store.claimLeased(slot, CALL, 2);

        assertFalse(store.storeOwned(slot, 1, "TEST-older"), "attempt 1 does not own attempt 2's claim");
        assertTrue(store.storeOwned(slot, 2, "TEST-answer-2"));
        assertEquals("TEST-answer-2", store.outcome(slot, 2));
    }

    @Test
    void aPostedLeaseReplaysItsAnswer() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:tests#1");
        store.claimLeased(slot, CALL, 1);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), "TEST-stored");

        var posted = assertInstanceOf(CommentIdempotencyStore.Leased.Posted.class,
                store.claimLeased(slot, Duration.ZERO, 1));
        assertEquals("TEST-stored", posted.postedRef());
    }

    private static final String FAILED_1 = "FAILED|1|true|the call failed";

    /** Review of PR #502, mole: a kept failure is replayed to its own attempt and taken over by the next one only. */
    @Test
    void aKeptFailureIsTakenOverOnlyByTheNextAttempt() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:perf#1");
        store.claimLeased(slot, CALL, 1);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), FAILED_1);

        var replayed = assertInstanceOf(CommentIdempotencyStore.Leased.Posted.class, store.claimLeased(slot, CALL, 1));
        assertEquals(FAILED_1, replayed.postedRef(), "a copy of attempt 1 replays its failure");
        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, CALL, 3), "no skipping");
        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, CALL, 2));
        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, CALL, 2), "once");
        assertNull(store.outcome(slot, 1), "attempt 1 reads nothing of attempt 2's claim");
    }

    /**
     * Beaver's trace on the real store: attempt 2 took over and its worker died; once its lease passed, a copy of
     * attempt 1 still finds the claim attempt 2's and never takes it, and attempt 2's own copy settles it.
     */
    @Test
    void anOlderAttemptNeverTakesALapsedNewerClaim() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:docs#1");
        store.claimLeased(slot, CALL, 1);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), FAILED_1);
        store.claimLeased(slot, Duration.ZERO, 2); // attempt 2 takes over, then dies: its lease is already over

        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, Duration.ZERO, 1));
        assertInstanceOf(CommentIdempotencyStore.Leased.Lapsed.class, store.claimLeased(slot, Duration.ZERO, 2),
                "attempt 2's own copy settles it rather than paying again");
    }

    /** Beaver's interleaving on the real store: attempt 1's delayed cleanup leaves attempt 2's live claim. */
    @Test
    void anOlderAttemptsCleanupKeepsTheNewerClaim() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:api#1");
        store.claimLeased(slot, CALL, 1);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), FAILED_1);
        store.claimLeased(slot, CALL, 2);

        store.release(slot, 1);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), "TEST-answer-2");

        assertEquals("TEST-answer-2", store.outcome(slot, 2), "attempt 2's answer was kept, not lost");
    }

    @Test
    void aReleasedLeaseLetsTheSameAttemptClaim() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:sql#1");
        store.claimLeased(slot, CALL, 1);

        store.release(slot, 1); // abandoned: nothing was kept

        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, CALL, 1));
    }
}
