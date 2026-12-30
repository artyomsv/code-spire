package dev.codespire.contract.lifecycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RecordCommand.ContinueReview;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.ReviewRequested;
import dev.codespire.contract.event.DomainEvent.ThreadOpened;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which claims the worker uses for a commit: a round that starts afresh has its own, and a push shares them. */
class ReviewLifecycleClaimRoundTest {

    private static final String PUSH = "UPDATED";

    private final ReviewLifecycle decider = new ReviewLifecycle();

    @ParameterizedTest
    @ValueSource(strings = {RequestReview.TRIGGER_RERUN, RequestReview.TRIGGER_RERUN_FULL, ReviveReview.TRIGGER,
            RestartReview.TRIGGER, ContinueReview.TRIGGER_PREFIX + "1"})
    void aRoundThatStartsAfreshHasItsOwnClaims(String trigger) {
        assertEquals(2, fold(requested("c1", PUSH), requested("c1", trigger)).claimRound("c1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {PUSH, RequestReview.TRIGGER_RETARGET})
    void aRoundOfAPushSharesTheClaimsOfItsCommit(String trigger) {
        assertEquals(0, fold(requested("c1", trigger)).claimRound("c1"));
    }

    /** The answer of the fresh round was paid for: a push back to the commit finds it, and an older one never. */
    @Test
    void aPushBackToACommitUsesTheClaimsOfItsLastFreshRound() {
        ReviewState back = fold(requested("c1", PUSH), requested("c1", RequestReview.TRIGGER_RERUN), requested("c2", PUSH),
                requested("c1", PUSH));
        assertEquals(2, back.claimRound("c1"));
        assertEquals(0, back.claimRound("c2"));
    }

    /** An answer from before the upgrade is under the shared claims, whatever asked for it. */
    @Test
    void aFreshRoundFromBeforeTheFieldSharesTheClaims() throws Exception {
        ReviewRequested stored = new ObjectMapper().readValue("{\"commit\":\"c1\",\"trigger\":\"rerun\"}", ReviewRequested.class);
        assertEquals(RequestReview.TRIGGER_RERUN, stored.trigger());
        assertEquals(0, fold(stored, requested("c2", PUSH), requested("c1", PUSH)).claimRound("c1"));
    }

    /** After a rollback an older version restarts the commit under the shared claims, and its answer is there. */
    @Test
    void aFreshRoundOfAnOlderVersionLeavesTheClaimsOfANewerOne() {
        assertEquals(0, fold(requested("c1", RequestReview.TRIGGER_RERUN),
                new ReviewRequested("c1", RestartReview.TRIGGER, false)).claimRound("c1"));
    }

    @Test
    void otherEventsKeepTheClaimRound() {
        assertEquals(1, fold(requested("c1", RequestReview.TRIGGER_RERUN), new ThreadOpened(new ThreadRef("TEST-thread"),
                "TEST-comment")).claimRound("c1"));
    }

    private static ReviewRequested requested(String commit, String trigger) {
        return new ReviewRequested(commit, trigger);
    }

    private ReviewState fold(DomainEvent... events) {
        ReviewState state = ReviewState.initial();
        for (DomainEvent event : events) state = decider.evolve(state, event);
        return state;
    }
}
