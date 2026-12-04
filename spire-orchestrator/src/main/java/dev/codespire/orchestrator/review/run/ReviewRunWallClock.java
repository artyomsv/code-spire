package dev.codespire.orchestrator.review.run;

import dev.codespire.orchestrator.factory.FactoryConfig;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

import java.time.Instant;

/**
 * Refuses to start when a review run's wall clock exceeds a build's (harness reviews, step 4). The run-worker refuses a
 * unit above its own bound, so a review allowed longer here would be paid for, dispatched and refused there.
 */
@ApplicationScoped
public class ReviewRunWallClock {

    @Inject
    FactoryConfig config;

    @Inject
    ReviewProjection projection;

    /** Past the run's wall clock: the unit start, the drain and the finish before the review moves on. */
    static final long RUN_DEADLINE_MARGIN_SECONDS = 600;

    void onStart(@Observes StartupEvent event) {
        check(config.reviewWallClockSeconds(), config.wallClockSeconds());
        checkCeiling(config.reviewWallClockSeconds(), config.reviewWallClockMaxSeconds(), config.wallClockSeconds());
    }

    /**
     * The ceiling a review run scales to (6c) sits between the review base and a build's bound.
     *
     * @throws IllegalStateException when {@code maxSeconds} is below {@code reviewSeconds} or above {@code buildSeconds}
     */
    static void checkCeiling(long reviewSeconds, long maxSeconds, long buildSeconds) {
        if (maxSeconds < reviewSeconds || maxSeconds > buildSeconds) {
            throw new IllegalStateException("spire.factory.review-wall-clock-max-seconds (" + maxSeconds
                    + ") must be at least spire.factory.review-wall-clock-seconds (" + reviewSeconds
                    + ") and at most spire.factory.wall-clock-seconds (" + buildSeconds + "); set "
                    + "SPIRE_FACTORY_REVIEW_WALL_CLOCK_MAX_SECONDS between them, and keep the run worker's "
                    + "SPIRE_RUN_MAX_WALL_CLOCK_SECONDS at or above it");
        }
    }

    /** A harness review run's wall clock for a diff of this size, or the base when it is unknown (6c). */
    public long forDiff(ReviewProjection.DiffSize size) {
        return ReviewWallClock.seconds(size, config.reviewWallClockSeconds(), config.reviewWallClockMaxSeconds());
    }

    /** The wall clock for the diff measured at this head; the base when none was. */
    public long forHead(String reviewId, String commit) {
        return forDiff(projection.diffSizeOf(reviewId, commit).orElse(null));
    }

    /**
     * A review run of {@code seconds} was dispatched now: until it can have ended at the latest, no progress is not a
     * stall, so a long run raises no REVIEW_STUCK (6c).
     */
    public void started(String reviewId, long seconds) {
        projection.setRunDeadline(reviewId, Instant.now().plusSeconds(seconds + RUN_DEADLINE_MARGIN_SECONDS));
    }

    /** @throws IllegalStateException when {@code reviewSeconds} is above {@code buildSeconds} */
    static void check(long reviewSeconds, long buildSeconds) {
        if (reviewSeconds > buildSeconds) {
            throw new IllegalStateException("spire.factory.review-wall-clock-seconds (" + reviewSeconds
                    + ") is above spire.factory.wall-clock-seconds (" + buildSeconds + "); lower the review bound "
                    + "(SPIRE_FACTORY_REVIEW_WALL_CLOCK_SECONDS) or raise the build bound, or every review run is "
                    + "refused by the run-worker after it was paid for");
        }
    }
}
