package dev.codespire.contract.lifecycle;

import dev.codespire.contract.command.RecordCommand.ContinueReview;
import dev.codespire.contract.command.RecordCommand.RecordCommentsPosted;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.ReviewRequested;
import dev.codespire.contract.event.DomainEvent.ReviewSuperseded;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The round of a continued work item is forced, but only on the review the item has seen. */
class ReviewLifecycleContinueTest {

    private static final String TRIGGER = "TEST-continue";

    private final ReviewLifecycle decider = new ReviewLifecycle();

    @Test
    void aReviewedCommitGetsANewRound() {
        ReviewState reviewing = reviewing("c1");
        ReviewState completed = fold(reviewing, decider.decide(new RecordCommentsPosted("c1", "TEST-summary", 0), reviewing));
        assertEquals(List.of(new ReviewRequested("c1", TRIGGER)), decider.decide(new ContinueReview("c1", TRIGGER, 1, "c1"), completed));
    }

    @Test
    void aRunInProgressIsSuperseded() {
        assertEquals(List.of(new ReviewSuperseded("c1"), new ReviewRequested("c1", TRIGGER)),
                decider.decide(new ContinueReview("c1", TRIGGER, 1, "c1"), reviewing("c1")));
    }

    @Test
    void aReviewWithNoRoundIsSeenAsNoCommit() {
        assertEquals(List.of(new ReviewRequested("c1", TRIGGER)),
                decider.decide(new ContinueReview("c1", TRIGGER, 0, null), ReviewState.initial()));
    }

    /** A push came between: its round stays, and the old commit is not reviewed over it. */
    @Test
    void anotherRoundOrAnotherCommitIsLeftAlone() {
        ReviewState pushed = reviewing("c2");
        assertTrue(decider.decide(new ContinueReview("c1", TRIGGER, 1, "c1"), pushed).isEmpty(), "another commit");
        assertTrue(decider.decide(new ContinueReview("c1", TRIGGER, 0, "c2"), pushed).isEmpty(), "another round");
    }

    private ReviewState reviewing(String head) {
        ReviewState initial = ReviewState.initial();
        return fold(initial, decider.decide(new RequestReview(head, "TEST", false), initial));
    }

    private ReviewState fold(ReviewState state, List<DomainEvent> events) {
        ReviewState folded = state;
        for (DomainEvent event : events) folded = decider.evolve(folded, event);
        return folded;
    }
}
