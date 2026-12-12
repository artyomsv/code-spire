package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.restart.ReviewRestart;
import jakarta.ws.rs.ClientErrorException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stop review (spired.dev #468): a review in progress is ended through the aggregate and its round's runs are cancelled;
 * a review that is not in progress is refused and nothing moves.
 */
class ReviewStopServiceTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    private static final ReviewStopService.Operator OPERATOR =
            new ReviewStopService.Operator("TEST-actor", "TEST-Operator");

    private final List<RecordCommand> recorded = new ArrayList<>();
    private final ReviewStopFakes.Written written =
            new ReviewStopFakes.Written(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

    /** The #468 shape: reviewing on round 3, with no run row; the pull request's state is never read. */
    @Test
    void aReviewingReviewIsEndedThroughTheAggregateAndItsRoundSuperseded() {
        ReviewStopFakes.service(lifecycle(ReviewState.Status.REVIEWING), written).stop(REPO, 7L, OPERATOR);

        assertEquals(List.of(new RecordCommand.CancelReview(ReviewStopService.STOPPED)), recorded);
        assertEquals(List.of(REVIEW_ID + "#3"), written.supersedes());
        assertEquals(List.of("Stopped by TEST-Operator at 1970-01-01 00:00 UTC."), written.notes());
        assertEquals(List.of("ReviewStopped by TEST-actor"), written.events());
    }

    @Test
    void aFinishedReviewIsRefusedAndNothingMoves() {
        ClientErrorException refused = assertThrows(ClientErrorException.class,
                () -> ReviewStopFakes.service(lifecycle(ReviewState.Status.COMPLETED), written).stop(REPO, 7L, OPERATOR));

        assertEquals(409, refused.getResponse().getStatus());
        assertTrue(String.valueOf(refused.getResponse().getEntity()).contains("not in progress"));
        assertTrue(recorded.isEmpty(), recorded.toString());
        assertTrue(written.supersedes().isEmpty(), written.supersedes().toString());
        assertTrue(written.notes().isEmpty(), written.notes().toString());
    }

    /** A failed review that restarts by itself: Stop takes the restart back, and the failure stays. */
    @Test
    void aFailedReviewsScheduledRestartIsCancelled() {
        ReviewStopService service = ReviewStopFakes.service(lifecycle(ReviewState.Status.FAILED), written);
        service.restarts = SagaRepositoryFakes.restarts(new ArrayList<>(), Optional.of(new ReviewRestart(
                new ReviewRestart.Failure(REVIEW_ID, "TESTSHA1", 3), 1, Instant.EPOCH, Instant.EPOCH,
                ReviewRestart.State.SCHEDULED)));

        service.stop(REPO, 7L, OPERATOR);

        assertEquals(List.of("ReviewRestartCancelled by TEST-actor"), written.events());
        assertTrue(recorded.isEmpty(), "the aggregate already ended: " + recorded);
        assertTrue(written.supersedes().isEmpty(), written.supersedes().toString());
    }

    /** A restart left from an earlier round, before the sweep ends it, is not something a finished review can stop. */
    @Test
    void aFinishedReviewNeverCancelsALeftoverRestart() {
        ReviewStopService service = ReviewStopFakes.service(lifecycle(ReviewState.Status.COMPLETED), written);
        service.restarts = SagaRepositoryFakes.restarts(new ArrayList<>(), Optional.of(new ReviewRestart(
                new ReviewRestart.Failure(REVIEW_ID, "TESTSHA1", 2), 1, Instant.EPOCH, Instant.EPOCH,
                ReviewRestart.State.SCHEDULED)));

        assertThrows(ClientErrorException.class, () -> service.stop(REPO, 7L, OPERATOR));
        assertTrue(written.events().isEmpty(), written.events().toString());
    }

    @Test
    void aFailedReviewWithNoRestartIsRefused() {
        ClientErrorException refused = assertThrows(ClientErrorException.class,
                () -> ReviewStopFakes.service(lifecycle(ReviewState.Status.FAILED), written).stop(REPO, 7L, OPERATOR));

        assertEquals(409, refused.getResponse().getStatus());
        assertTrue(written.events().isEmpty(), written.events().toString());
    }

    private ReviewLifecycleService lifecycle(ReviewState.Status status) {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                recorded.add(command);
                return List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 7L, status, "TESTSHA1", Set.of(), null, Map.of(), Set.of(), 3);
            }
        };
    }
}
