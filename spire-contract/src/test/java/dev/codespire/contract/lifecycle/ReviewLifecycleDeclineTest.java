package dev.codespire.contract.lifecycle;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.command.RecordCommand.RecordFindingDeclined;
import dev.codespire.contract.command.RecordCommand.RecordFollowUp;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.FindingDeclined;
import dev.codespire.contract.event.DomainEvent.FollowUpRecorded;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round-aware re-review, slice 3: the aggregate records a declined finding once, and never a BLOCKER. */
class ReviewLifecycleDeclineTest {

    private static final ThreadRef THREAD = new ThreadRef("TEST-thread-1");

    private final ReviewLifecycle decider = new ReviewLifecycle();

    private ReviewState given(DomainEvent... history) {
        ReviewState state = decider.initialState();
        for (DomainEvent e : history) {
            state = decider.evolve(state, e);
        }
        return state;
    }

    private List<DomainEvent> when(ReviewState state, RecordCommand command) {
        return decider.decide(command, state);
    }

    private static RecordFindingDeclined decline(ThreadRef thread, Severity severity) {
        return new RecordFindingDeclined(thread, "src/A.java", 12, severity, Decline.Source.REPLY, "TEST-actor-1", 3);
    }

    @Test
    void aDeclineAppendsTheCoordinatesOnly() {
        assertEquals(List.of(new FindingDeclined(THREAD, "src/A.java", 12, Severity.MAJOR, Decline.Source.REPLY,
                "TEST-actor-1", 3)), when(given(), decline(THREAD, Severity.MAJOR)));
    }

    @Test
    void aDeclineIsRecordedOnce() {
        ReviewState state = given(when(given(), decline(THREAD, Severity.MINOR)).toArray(DomainEvent[]::new));

        assertTrue(when(state, decline(THREAD, Severity.MINOR)).isEmpty());
    }

    @Test
    void aTurnInADeclinedThreadKeepsItDeclined() {
        ReviewState state = given(new FindingDeclined(THREAD, "src/A.java", 12, Severity.MINOR,
                Decline.Source.RECONCILE, "TEST-actor-1", 2), new FollowUpRecorded(THREAD, "TEST-comment-9"));

        assertTrue(when(state, decline(THREAD, Severity.MINOR)).isEmpty());
        assertTrue(when(state, new RecordFollowUp(THREAD, "TEST-comment-10")).size() == 1,
                "a reply in a declined thread is still recorded");
    }

    @Test
    void aBlockerIsNeverDeclined() {
        assertTrue(when(given(), decline(THREAD, Severity.BLOCKER)).isEmpty());
    }

    @Test
    void aDeclineWithoutThreadIsRefused() {
        assertTrue(when(given(), decline(null, Severity.MAJOR)).isEmpty());
        assertTrue(when(given(), decline(new ThreadRef(null), Severity.MAJOR)).isEmpty());
    }

    @Test
    void anotherThreadIsDeclinedOnItsOwn() {
        ReviewState state = given(new FindingDeclined(THREAD, "src/A.java", 12, Severity.MINOR,
                Decline.Source.REPLY, "TEST-actor-1", 2));

        assertEquals(1, when(state, decline(new ThreadRef("TEST-thread-2"), Severity.MINOR)).size());
    }
}
