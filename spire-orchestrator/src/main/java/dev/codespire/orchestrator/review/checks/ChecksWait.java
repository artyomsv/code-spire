package dev.codespire.orchestrator.review.checks;

import java.time.Instant;
import java.util.UUID;

/**
 * A review's wait for the checks on {@code head} (review waits for CI, V121), as one row of {@code review_checks_wait}.
 * {@code round} identifies the run: the count of {@code ReviewRequested} in the review's stream when the wait began, so
 * a re-run on the same head is another run. {@code untrusted} is the fork flag the review's {@code FetchDiff} carries;
 * the credential is packed again when the review starts. {@code failedChecks} names the failed checks of a skip, and
 * for a start on the timeout the required checks that never reported (V150), null when every one did.
 */
public record ChecksWait(String reviewId, UUID repositoryId, String head, int round, boolean untrusted,
                         Instant waitingSince, Stage stage, String failedChecks) {

    /**
     * Where the run is: ADMITTED until its review header is set up, then WAITING; its claimed stages (STARTING,
     * STARTING_UNFINISHED, SKIPPING, REVIVING) are the recoverable intent of an outcome not yet complete. STARTED,
     * TIMED_OUT and REVIVED are terminal and stay as the admission record later writes fence on. SKIPPED is final for
     * its round's checks wait, but a green read of its head may claim it REVIVING (ChecksRecheckStore).
     */
    public enum Stage {
        ADMITTED, WAITING, STARTING, STARTING_UNFINISHED, SKIPPING, STARTED, SKIPPED, TIMED_OUT,
        /** A skipped run whose checks read green, claimed for revival: the recoverable intent (SkippedRunRevival). */
        REVIVING,
        /** A revival that started its round at once ("Immediately"); a waiting round replaces the row instead. */
        REVIVED;

        /** The stored form ({@code review_checks_wait.state}). */
        public String stored() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        /** Where a claimed outcome ends once it is complete. */
        Stage terminal() {
            return switch (this) {
                case STARTING_UNFINISHED -> TIMED_OUT;
                case SKIPPING -> SKIPPED;
                default -> STARTED;
            };
        }

        static Stage ofStored(String state) {
            return valueOf(state.toUpperCase(java.util.Locale.ROOT));
        }
    }

    /** A newly admitted run of the review: nothing reads it until it is made ready. */
    public static ChecksWait admitted(Run run, UUID repositoryId) {
        return new ChecksWait(run.reviewId(), repositoryId, run.head(), run.round(), false, Instant.now(), Stage.ADMITTED,
                null);
    }

    /** The same run with the fork flag its review's start sends. */
    public ChecksWait withUntrusted(boolean value) {
        return new ChecksWait(reviewId, repositoryId, head, round, value, waitingSince, stage, failedChecks);
    }

    /** The same wait in another stage, after a successful claim. */
    public ChecksWait at(Stage next) {
        return new ChecksWait(reviewId, repositoryId, head, round, untrusted, waitingSince, next, failedChecks);
    }

    /**
     * The same wait claimed as a start on the timeout, naming the required checks that never reported, one per line: a
     * check's name may hold a comma ("kubernetes arm, cilium"). A line break inside a name is stored as a space, so the
     * lines are the names and their count is the count.
     */
    public ChecksWait unfinished(java.util.List<String> missing) {
        return new ChecksWait(reviewId, repositoryId, head, round, untrusted, waitingSince, Stage.STARTING_UNFINISHED,
                missing.isEmpty() ? null : String.join("\n", missing.stream().map(ChecksWait::oneLine).toList()));
    }

    private static String oneLine(String name) {
        return name.replaceAll("\\R", " ");
    }

    /** The same wait claimed as a skip of {@code failed}. */
    public ChecksWait skipping(String failed) {
        return new ChecksWait(reviewId, repositoryId, head, round, untrusted, waitingSince, Stage.SKIPPING, failed);
    }

    public Run run() {
        return new Run(reviewId, head, round);
    }

    /** The run a wait belongs to: the review, its head and its round. */
    public record Run(String reviewId, String head, int round) {
    }
}
