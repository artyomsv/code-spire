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

        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, CALL));
        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, CALL),
                "a second delivery while the first call runs must not pay for another");
    }

    @Test
    void anExpiredLeaseIsReclaimed() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:combined#1");
        store.claimLeased(slot, Duration.ZERO); // a handler that died mid-call

        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, Duration.ZERO),
                "once the lease passed, a later delivery owns the slot");
    }

    @Test
    void aPostedLeaseReplaysItsAnswer() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:tests#1");
        store.claimLeased(slot, CALL);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), "TEST-stored");

        var posted = assertInstanceOf(CommentIdempotencyStore.Leased.Posted.class, store.claimLeased(slot, Duration.ZERO));
        assertEquals("TEST-stored", posted.postedRef());
    }

    /** Review of PR #502, mole: a kept failure is taken over once, by the next attempt, and only from what was read. */
    @Test
    void aKeptFailureIsReclaimedOnce() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:perf#1");
        store.claimLeased(slot, CALL);
        store.markPosted(slot.reviewId(), slot.commit(), slot.anchorKey(), "FAILED|1|true|the call failed");

        assertFalse(store.reclaim(slot, "FAILED|0|true|another"), "only the outcome that was read");
        assertTrue(store.reclaim(slot, "FAILED|1|true|the call failed"));
        assertFalse(store.reclaim(slot, "FAILED|1|true|the call failed"), "a second delivery loses");
        assertInstanceOf(CommentIdempotencyStore.Leased.Held.class, store.claimLeased(slot, CALL),
                "the new attempt holds a live lease");
    }

    @Test
    void aReleasedLeaseLetsTheRetryClaim() {
        CommentIdempotencyStore.Slot slot = new CommentIdempotencyStore.Slot(reviewId(), "abc", "LLM:agent:docs#1");
        store.claimLeased(slot, CALL);

        store.release(slot); // the call failed: the second dispatch must be able to make it

        assertInstanceOf(CommentIdempotencyStore.Leased.Won.class, store.claimLeased(slot, CALL));
    }
}
