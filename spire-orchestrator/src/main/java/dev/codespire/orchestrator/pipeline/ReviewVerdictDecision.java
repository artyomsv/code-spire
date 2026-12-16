package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.repository.BlockApprovalAt;

import java.util.Locale;

/**
 * The verdict rule (ADR-047 §4.1). Pure, so the rule is testable without the projection: what the
 * findings say is the assessment; whether the repository lets the bot change merge state decides what
 * is posted. Which findings block is the repository's "Block approval at" (V115).
 */
public final class ReviewVerdictDecision {

    public static final String REASON_DEGRADED = "degraded";
    public static final String REASON_NO_BLOCKERS = "no_open_blockers";
    public static final String REASON_SETTING_OFF = "setting_off";
    public static final String REASON_REPOSITORY_UNKNOWN = "repository_unknown";
    public static final String REASON_IDENTITY_UNKNOWN = "reviewer_identity_unknown";
    public static final String REASON_CHECKS_UNFINISHED = "checks_unfinished";
    public static final String REASON_CHECKS_UNCONFIRMED = "checks_unconfirmed";
    public static final String REASON_PARTIAL = "partial_review";
    public static final String REASON_AGENT_FAILED = "agent_failed";
    /** A result from a review worker before the round limit posted Majors listed one: it does not approve. */
    public static final String REASON_ROUND_LIMIT = "round_limit";

    public record Decision(ReviewVerdict assessment, ReviewVerdict verdict, boolean mayApprove, String reason) {
        /** The timeline line: what is posted, what the findings said, and why they differ when they do. */
        public String detail() {
            return "verdict:" + verdict + " · assessment:" + assessment + " · " + reason;
        }
    }

    /**
     * What the rule decides from.
     *
     * @param openBlocking the open findings at or above {@code blockAt}
     * @param blockAt the repository's "Block approval at"; null is {@link BlockApprovalAt#DEFAULT}, as for an unknown
     *     repository
     * @param reviewerMayApprove the repository's "reviewer may approve"; null when the repository is unknown
     * @param reviewerIdentityKnown whether the reviewer registration has a bot identity — without one the
     *     land gate could not tell the bot's own Approve from a human's (spec §1)
     * @param raised why {@code blockAt} is not the repository's own level (round-aware re-review): the round and the
     *     repository's level, e.g. {@code round 4, repository level minor}; null when it is the repository's own
     */
    public record VerdictFacts(boolean degraded, int openBlocking, BlockApprovalAt blockAt, Boolean reviewerMayApprove,
                               boolean reviewerIdentityKnown, String raised) {

        /** Facts at the repository's own level: every call site from before the round-aware re-review. */
        public VerdictFacts(boolean degraded, int openBlocking, BlockApprovalAt blockAt, Boolean reviewerMayApprove,
                            boolean reviewerIdentityKnown) {
            this(degraded, openBlocking, blockAt, reviewerMayApprove, reviewerIdentityKnown, null);
        }

        BlockApprovalAt level() {
            return blockAt == null ? BlockApprovalAt.DEFAULT : blockAt;
        }
    }

    private ReviewVerdictDecision() {
    }

    public static Decision decide(VerdictFacts facts) {
        boolean blocked = facts.openBlocking() > 0;
        ReviewVerdict assessment = facts.degraded() ? ReviewVerdict.COMMENT
                : blocked ? ReviewVerdict.REQUEST_CHANGES : ReviewVerdict.APPROVE;
        String why = facts.degraded() ? REASON_DEGRADED : openReason(facts);
        String hold = holdReason(facts);
        boolean mayApprove = hold == null;
        // Why the assessment, then why it is not posted: the blocker count is not lost to the hold (M-8).
        String reason = mayApprove ? why : why + " · " + hold;
        return new Decision(assessment, mayApprove ? assessment : ReviewVerdict.COMMENT, mayApprove, reason);
    }

    /**
     * The count and the level it was taken at. BLOCKER keeps the words the timeline used before the setting existed
     * ({@code open_blockers=N}, {@code no_open_blockers}); another level names itself, so an operator can see why a
     * MAJOR held a pull request ({@code open_at_or_above_major=N}, {@code no_open_at_or_above_major}).
     */
    private static String openReason(VerdictFacts facts) {
        String reason = countAtLevel(facts);
        return facts.raised() == null ? reason : reason + " · " + facts.raised();
    }

    private static String countAtLevel(VerdictFacts facts) {
        BlockApprovalAt level = facts.level();
        if (level == BlockApprovalAt.BLOCKER) {
            return facts.openBlocking() > 0 ? "open_blockers=" + facts.openBlocking() : REASON_NO_BLOCKERS;
        }
        String counted = "open_at_or_above_" + level.name().toLowerCase(Locale.ROOT);
        return facts.openBlocking() > 0 ? counted + "=" + facts.openBlocking() : "no_" + counted;
    }

    /**
     * A review that started before its checks finished (review waits for CI, the 60-minute timeout) never approves: it
     * is posted as a Comment whatever the findings say, as with "Reviewer may approve" off. The assessment is kept.
     */
    public static Decision holdForUnfinishedChecks(Decision decision) {
        return heldForChecks(decision, REASON_CHECKS_UNFINISHED);
    }

    /** The same hold when the run could not be identified, so whether its CI had finished is unknown (V121). */
    public static Decision holdForUnconfirmedChecks(Decision decision) {
        return heldForChecks(decision, REASON_CHECKS_UNCONFIRMED);
    }

    private static Decision heldForChecks(Decision decision, String hold) {
        String reason = decision.reason() == null ? hold : decision.reason() + " · " + hold;
        return new Decision(decision.assessment(), ReviewVerdict.COMMENT, false, reason);
    }

    /**
     * A review that did not see its whole diff never approves (review input limit, PR 456): files were skipped or cut
     * ({@code omittedFiles}), the diff was clipped, or an older result says only that something was clipped. An
     * approving assessment is posted as a Comment; a blocking one still requests changes, since a partial review can
     * only understate what blocks. The assessment is kept, as for the CI holds.
     */
    public static Decision holdForPartialReview(Decision decision) {
        if (decision.assessment() != ReviewVerdict.APPROVE) {
            return decision;
        }
        String reason = decision.reason() == null ? REASON_PARTIAL : decision.reason() + " · " + REASON_PARTIAL;
        return new Decision(decision.assessment(), ReviewVerdict.COMMENT, false, reason);
    }

    /**
     * Whether the review may not have seen every changed line: the rule {@link #holdForPartialReview} applies to. A cut
     * context, code context or prior-findings list alone does not hold an approval (context cut design, 2026-11-27):
     * every changed line was still reviewed, and the posted note says what was cut.
     */
    public static boolean isPartial(ReviewResult result) {
        return result.diffNotWhole();
    }

    /**
     * A review one of whose agents did not finish never approves (review agents, spec §6): an approving assessment is
     * posted as a Comment with {@link #REASON_AGENT_FAILED}; a blocking one still requests changes, since a missing
     * agent can only understate what blocks. The assessment is kept, as for the partial hold.
     */
    public static Decision holdForFailedAgents(Decision decision) {
        if (decision.assessment() != ReviewVerdict.APPROVE) {
            return decision;
        }
        String reason = decision.reason() == null ? REASON_AGENT_FAILED
                : decision.reason() + " · " + REASON_AGENT_FAILED;
        return new Decision(decision.assessment(), ReviewVerdict.COMMENT, false, reason);
    }

    /**
     * A result from a review worker from before the round limit posted Majors (it counts listed Majors in
     * {@code limitHeld}): an approving assessment is posted as a Comment with {@link #REASON_ROUND_LIMIT}; a blocking
     * one still requests changes. The assessment is kept, as for the other holds. For one release, during the upgrade
     * (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4); then removed.
     */
    public static Decision holdForRoundLimit(Decision decision) {
        if (decision.assessment() != ReviewVerdict.APPROVE) {
            return decision;
        }
        String reason = decision.reason() == null ? REASON_ROUND_LIMIT
                : decision.reason() + " · " + REASON_ROUND_LIMIT;
        return new Decision(decision.assessment(), ReviewVerdict.COMMENT, false, reason);
    }

    /** Whether any of the review's agents did not finish: the rule {@link #holdForFailedAgents} applies to. */
    public static boolean hasFailedAgents(ReviewResult result) {
        return !result.failedAgents().isEmpty();
    }

    /** Why the bot may not change merge state here; null when it may. */
    private static String holdReason(VerdictFacts facts) {
        if (facts.reviewerMayApprove() == null) return REASON_REPOSITORY_UNKNOWN;
        if (!facts.reviewerMayApprove()) return REASON_SETTING_OFF;
        if (!facts.reviewerIdentityKnown()) return REASON_IDENTITY_UNKNOWN;
        return null;
    }
}
