package dev.codespire.contract.command;

import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;

/**
 * Record commands go to the ReviewLifecycle decider and append domain events
 * (CONTRACT §5/§6). Sagas translate integration results into these.
 */
public sealed interface RecordCommand {

    /** A command that may start a run on {@code commit}: what review admission (ReviewStartGate) accepts. */
    sealed interface RunRequest extends RecordCommand {
        String commit();
    }

    /** force=true bypasses the reviewed-commit idempotency (FR-12, "/review"). */
    record RequestReview(String commit, String trigger, boolean force) implements RunRequest {

        /** A Re-run, from the dashboard or a {@code /review} comment. */
        public static final String TRIGGER_RERUN = "rerun";

        /** The dashboard's "Re-run as full review": the round count starts again (round-aware re-review, slice 4). */
        public static final String TRIGGER_RERUN_FULL = "rerun_full";

        /** The pull request's target branch changed: the round count starts again (slice 4). */
        public static final String TRIGGER_RETARGET = "retarget";

        /** Whether a request with {@code trigger} starts the round count again, so its round is a full review. */
        public static boolean resetsRounds(String trigger) {
            return TRIGGER_RERUN_FULL.equals(trigger) || TRIGGER_RETARGET.equals(trigger);
        }

        /**
         * Whether a round with {@code trigger} was asked for on a commit that can have an answer already. Such a round
         * works again and never takes what an earlier round of the commit stored; a push takes it.
         */
        public static boolean startsAfresh(String trigger) {
            return TRIGGER_RERUN.equals(trigger) || TRIGGER_RERUN_FULL.equals(trigger)
                    || ReviveReview.TRIGGER.equals(trigger) || RestartReview.TRIGGER.equals(trigger)
                    || ContinueReview.started(trigger);
        }
    }

    /**
     * Review waits for CI: the checks on {@code commit} that skipped run {@code round} passed on a re-run, so the head is
     * reviewed again. Accepted only while the run that ended last is that very run, ended by a cancel with
     * {@code reason} ({@code CHECKS_FAILED}): an operator's stop, a close, a newer commit or a newer round is never
     * revived, and the condition is evaluated on the history the append is made on.
     */
    record ReviveReview(String commit, int round, String reason) implements RunRequest {
        /** The {@code ReviewRequested} trigger a revival appends. */
        public static final String TRIGGER = "checks-passed";
    }

    /**
     * Automatic restart: run {@code round} on {@code commit} failed for a cause that can go away, so the head is reviewed
     * again. Accepted only while that failure is how the review stands: a Re-run, a newer commit or a restart already
     * made is a no-op. A refusal ends a run as failed too, so only the one that scheduled the restart knows its cause.
     */
    record RestartReview(String commit, int round) implements RunRequest {
        /** The {@code ReviewRequested} trigger a restart appends. */
        public static final String TRIGGER = "auto-restart";
    }

    /**
     * A work item that an operator continued needs a new round at {@code commit}, even when that commit was reviewed. It is
     * forced as a Re-run is, but accepted only while the review has the round and the commit it had before the item read its
     * branch: a push that was registered meanwhile keeps its own round. The history the append is made on decides.
     *
     * @param seenCommit null while the review had no round
     */
    record ContinueReview(String commit, String trigger, int seenRound, String seenCommit) implements RunRequest {
        /** Starts the {@code ReviewRequested} trigger; the review attempt of the work item follows. */
        public static final String TRIGGER_PREFIX = "resume-review:";

        /** Whether a round with this trigger is that of a Continue; null for a review without a round. */
        public static boolean started(String trigger) {
            return trigger != null && trigger.startsWith(TRIGGER_PREFIX);
        }
    }

    /** Only PR-close/operator actions emit this — NEVER supersede (ADR-013). */
    record CancelReview(String reason) implements RecordCommand {
    }

    /**
     * Review waits for CI: the checks on {@code commit} failed in run {@code round}, so that run ends without a review.
     * Guarded by commit==currentCommit and round==the current round, so a skip decided for a run a newer commit or a
     * re-run of the same head has since replaced is a no-op and never cancels the newer run.
     */
    record SkipReview(String commit, int round, String reason) implements RecordCommand {
    }

    record RecordReviewOutcome(String commit, int findingsCount, String summaryDigest) implements RecordCommand {
    }

    record RecordCommentsPosted(String commit, String summaryCommentId, int count) implements RecordCommand {
    }

    /** Guarded by commit==currentCommit — a stale failure from a superseded run is a no-op (CONTRACT §6). */
    record RecordFailure(String commit, String phase, boolean retryable) implements RecordCommand {
    }

    /** The held command and failure revision are checked under the round lock before this reaches the aggregate. */
    record ResumePosting(String commit, int round) implements RecordCommand {
    }

    record OpenThread(ThreadRef threadRef, String parentCommentId) implements RecordCommand {
    }

    record RecordFollowUp(ThreadRef threadRef, String commentId) implements RecordCommand {
    }

    /**
     * A human ran {@code /finding} in a review thread. The message rides here on its way to the
     * encrypted read model; it does NOT reach the domain event, which keeps only the anchor and
     * severity (a finding message may quote source code — DATA-MODEL §5).
     */
    record RaiseConversationFinding(ThreadRef threadRef, String path, int line, Severity severity,
                                    String message, String triggeringCommentId) implements RecordCommand {
    }

    /**
     * A person with push access declined the finding of {@code threadRef} (round-aware re-review, slice 3).
     * Coordinates and ids only: the reason stays in the forge thread. {@code reviewRound} is the round it was seen in.
     */
    record RecordFindingDeclined(ThreadRef threadRef, String path, int line, Severity severity,
                                 Decline.Source source, String actorId, int reviewRound) implements RecordCommand {
    }
}
