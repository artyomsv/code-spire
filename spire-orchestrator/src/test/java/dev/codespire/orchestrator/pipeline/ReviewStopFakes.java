package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A {@link ReviewStopService} over hand-written fakes. Every method a stop reaches is overridden, because an
 * un-overridden one opens a real database (CLAUDE.md, saga test fakes). The clock is the epoch, an obviously synthetic
 * time.
 */
final class ReviewStopFakes {

    private ReviewStopFakes() {
    }

    /** What the stop wrote: the notes, the event lines and the rounds it superseded. */
    record Written(List<String> notes, List<String> events, List<String> supersedes) {
    }

    static ReviewStopService service(ReviewLifecycleService lifecycle, Written written) {
        ReviewStopService service = new ReviewStopService();
        service.lifecycle = lifecycle;
        service.projection = projection(written);
        service.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
        service.runCancellation = new ReviewRunCancellation() {
            @Override
            public void supersede(String reviewId, int supersededRound) {
                written.supersedes().add(reviewId + "#" + supersededRound);
            }

            @Override
            public void close(String reviewId) {
                throw new AssertionError("a stop supersedes its round; it never closes the pull request");
            }
        };
        service.restarts = SagaRepositoryFakes.noRestarts(new ArrayList<>());
        service.clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        return service;
    }

    private static TestRepositoryProjection projection(Written written) {
        return new TestRepositoryProjection() {
            @Override
            public Optional<String> commitOf(String reviewId) {
                return Optional.of("TESTSHA1");
            }

            @Override
            public void touch(String reviewId) {
            }

            @Override
            public void clearScheduledRetry(String reviewId) {
            }

            @Override
            public void setNote(String reviewId, String note) {
                written.notes().add(note);
            }

            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                written.events().add(type + " " + detail);
            }
        };
    }
}
