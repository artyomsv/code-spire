package dev.codespire.contract.lifecycle;

import dev.codespire.contract.command.RecordCommand.RecordFailure;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.ReviewCancelled;
import dev.codespire.contract.event.DomainEvent.ReviewRequested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Automatic restart: a failed run is reviewed again only while the review still stands at that very failure. */
class ReviewLifecycleRestartTest {

    private final ReviewLifecycle decider = new ReviewLifecycle();

    @Test
    void aFailedRunIsRestartedAsTheNextRound() {
        ReviewState failed = failed("c1");
        List<DomainEvent> events = decider.decide(new RestartReview("c1", 1), failed);
        assertEquals(List.of(new ReviewRequested("c1", RestartReview.TRIGGER)), events);
        ReviewState restarted = fold(failed, events);
        assertEquals(2, restarted.round());
        assertTrue(restarted.isReviewing());
        assertEquals(RestartReview.TRIGGER, restarted.runTrigger());
    }

    @Test
    void anEarlierRoundOrAnotherHeadIsNotRestarted() {
        ReviewState failed = failed("c1");
        assertTrue(decider.decide(new RestartReview("c1", 0), failed).isEmpty(), "an earlier round");
        assertTrue(decider.decide(new RestartReview("c0", 1), failed).isEmpty(), "another head");
    }

    @Test
    void aRunInProgressOrStoppedIsNotRestarted() {
        ReviewState reviewing = reviewing("c1");
        assertTrue(decider.decide(new RestartReview("c1", 1), reviewing).isEmpty());
        ReviewState stopped = decider.evolve(reviewing, new ReviewCancelled("STOPPED"));
        assertTrue(decider.decide(new RestartReview("c1", 1), stopped).isEmpty());
    }

    /** Two restarts of one failure: the second finds the run it would restart already replaced. */
    @Test
    void aRestartIsMadeOnce() {
        ReviewState failed = failed("c1");
        ReviewState restarted = fold(failed, decider.decide(new RestartReview("c1", 1), failed));
        assertTrue(decider.decide(new RestartReview("c1", 1), restarted).isEmpty());
    }

    @Test
    void resumeReplaysOnlyTheFailedPostingRound() {
        dev.codespire.contract.command.RecordCommand.ResumePosting resume = new dev.codespire.contract.command.RecordCommand.ResumePosting("c1", 1);
        ReviewState started = reviewing("c1");
        ReviewState failed = decider.evolve(started, new DomainEvent.ReviewFailedTerminally("c1", "post-comments"));
        assertTrue(decider.decide(new RestartReview("c1", 1), failed).isEmpty());
        assertTrue(decider.decide(resume, failed("c1")).isEmpty());
        assertTrue(decider.decide(resume, decider.evolve(started, new ReviewCancelled("STOPPED"))).isEmpty());
        assertTrue(decider.decide(resume, failed.nextRound().withFailurePhase("post-comments")).isEmpty());
        List<DomainEvent> events = decider.decide(resume, failed);
        assertEquals(List.of(new DomainEvent.ReviewPostingResumed("c1", 1)), events);
        ReviewState resumed = fold(failed, events);
        assertEquals(started, resumed);
        assertTrue(decider.decide(resume, resumed).isEmpty());
        assertTrue(decider.decide(resume, decider.evolve(resumed, new DomainEvent.ReviewCompleted("c1", "r"))).isEmpty());
    }

    private ReviewState reviewing(String head) {
        ReviewState initial = ReviewState.initial();
        return fold(initial, decider.decide(new RequestReview(head, "TEST", false), initial));
    }

    private ReviewState failed(String head) {
        ReviewState reviewing = reviewing(head);
        return fold(reviewing, decider.decide(new RecordFailure(head, "generate", false), reviewing));
    }

    private ReviewState fold(ReviewState state, List<DomainEvent> events) {
        ReviewState folded = state;
        for (DomainEvent event : events) folded = decider.evolve(folded, event);
        return folded;
    }
}
