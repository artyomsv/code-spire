package dev.codespire.contract.lifecycle;

import dev.codespire.contract.command.RecordCommand.OpenThread;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.ReviewCancelled;
import dev.codespire.contract.event.DomainEvent.ReviewRequested;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review waits for CI: a run skipped for failed checks is reviewed again when they pass on a re-run of the same commit,
 * and only that run (ADR-047, amended 2026-12-10). The condition is the decider's, so a retried append re-evaluates it.
 */
class ReviewLifecycleReviveTest {

    private static final String FAILED = "CHECKS_FAILED";
    private final ReviewLifecycle decider = new ReviewLifecycle();

    @Test
    void aSkippedRunIsRevivedAsTheNextRound() {
        ReviewState skipped = skipped("c1");
        List<DomainEvent> events = decider.decide(new ReviveReview("c1", 1, FAILED), skipped);
        assertEquals(List.of(new ReviewRequested("c1", ReviveReview.TRIGGER)), events);
        ReviewState revived = fold(skipped, events);
        assertEquals(2, revived.round());
        assertTrue(revived.isReviewing());
        assertNull(revived.cancelReason(), "a new run clears the reason the last one ended with");
        assertEquals(ReviveReview.TRIGGER, revived.runTrigger(), "the run knows it was started by a revival");
        ReviewState rerun = fold(revived, decider.decide(new RequestReview("c1", "rerun", true), revived));
        assertEquals("rerun", rerun.runTrigger(), "a Re-run on the same head is told apart by its trigger");
    }

    /** An operator's stop ends the run as a cancel too; a green check never restarts it. */
    @Test
    void aStoppedRunIsNotRevived() {
        ReviewState stopped = decider.evolve(reviewing("c1"), new ReviewCancelled("STOPPED"));
        assertTrue(decider.decide(new ReviveReview("c1", 1, FAILED), stopped).isEmpty());
    }

    @Test
    void anEarlierRoundOrAnotherHeadIsNotRevived() {
        ReviewState skipped = skipped("c1");
        assertTrue(decider.decide(new ReviveReview("c1", 0, FAILED), skipped).isEmpty(), "an earlier round");
        assertTrue(decider.decide(new ReviveReview("c0", 1, FAILED), skipped).isEmpty(), "another head");
    }

    /** A push admitted first (a new head reviewing) is never superseded by a revival of the old head. */
    @Test
    void aNewerHeadIsNeverSuperseded() {
        ReviewState pushed = fold(skipped("c1"), decider.decide(new RequestReview("c2", "UPDATED", false), skipped("c1")));
        assertTrue(decider.decide(new ReviveReview("c1", 1, FAILED), pushed).isEmpty());
    }

    /** Two revivals of one skip: the second finds the run it would revive already replaced. */
    @Test
    void aRevivalIsMadeOnce() {
        ReviewState skipped = skipped("c1");
        ReviewState revived = fold(skipped, decider.decide(new ReviveReview("c1", 1, FAILED), skipped));
        assertTrue(decider.decide(new ReviveReview("c1", 1, FAILED), revived).isEmpty());
    }

    /** The reason survives events that do not end or start a run, such as a conversation thread. */
    @Test
    void theCancelReasonSurvivesAThreadEvent() {
        ReviewState skipped = skipped("c1");
        ReviewState threaded = fold(skipped, decider.decide(new OpenThread(new ThreadRef("TEST-thread"), "TEST-c"),
                skipped));
        assertEquals(FAILED, threaded.cancelReason());
        assertEquals(1, decider.decide(new ReviveReview("c1", 1, FAILED), threaded).size());
    }

    private ReviewState skipped(String commit) {
        return decider.evolve(reviewing(commit), new ReviewCancelled(FAILED));
    }

    private ReviewState reviewing(String commit) {
        return decider.evolve(decider.initialState(), new ReviewRequested(commit, "OPENED"));
    }

    private ReviewState fold(ReviewState state, List<DomainEvent> events) {
        ReviewState folded = state;
        for (DomainEvent event : events) folded = decider.evolve(folded, event);
        return folded;
    }
}
