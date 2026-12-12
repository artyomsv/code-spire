package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.readmodel.ReviewRoundState;
import dev.codespire.orchestrator.settings.ReviewRoundLimit;
import org.jboss.logging.Logger;

/**
 * The round limit's hold on one post (round-aware re-review slice 4, spec §6): a round that held back a new Major or
 * above, or any round at the limit once the limit has held the pull request since the last reset, does not approve, so
 * the bot stops and a person decides. One instance per post, as {@link ReviewPostSettings} is. Either source may be null
 * in a hand-built test saga, which then reviews with no limit.
 */
final class RoundLimitHold {

    private static final Logger LOG = Logger.getLogger(RoundLimitHold.class);

    private final ReviewRoundLimit setting;
    private final ReviewRoundState state;
    /** Whether this round is at the round limit. */
    private boolean atLimit;
    /**
     * Whether this round is known to be below the limit, or no limit is set: only then is an earlier hold released. A
     * round that could not be read is neither: a transient fault is not a person's decision (review of PR
     * artyomsv/code-spire#539).
     */
    private boolean belowLimit;
    /** Whether the hold turned this review's approval into a Comment. */
    private boolean held;

    RoundLimitHold(ReviewPostSettings.RoundLimitSources sources) {
        this.setting = sources.setting();
        this.state = sources.state();
    }

    /** Whether a round limit is set: then the round is read at every blocking level. */
    boolean limitSet() {
        return setting != null && setting.current() != ReviewRound.NO_LIMIT;
    }

    /** The round being posted; null when it was not read or could not be. */
    void observe(ReviewRound round) {
        atLimit = round != null && round.atLimit();
        belowLimit = round != null ? !round.atLimit() : !limitSet();
    }

    /**
     * The decision with the hold applied. Only an approving assessment changes, so an open Blocker still requests
     * changes. A persisted hold is read only at the limit: raising the setting above the round, or turning it off, is
     * the operator's word.
     */
    ReviewVerdictDecision.Decision apply(String reviewId, ReviewResult visible, ReviewVerdictDecision.Decision decision) {
        boolean holds = visible.limitHeld() > 0 || (atLimit && raised(reviewId));
        if (!holds || decision.assessment() != ReviewVerdict.APPROVE) {
            return decision;
        }
        held = true;
        return ReviewVerdictDecision.holdForRoundLimit(decision);
    }

    /** Whether the hold turned this review's approval into a Comment: no approved label, and the pull request is marked. */
    boolean held() {
        return held;
    }

    /**
     * Records the hold before the post is sent, so the land gate never sees the round complete without it (plan review
     * C2). A held round marks the head. A round known to be below the limit (the setting raised), or any round once the
     * limit is turned off, clears an earlier hold, so the land gate and the attention row follow the verdict (review of
     * PR artyomsv/code-spire#539). At the limit with nothing to hold (an open Blocker), or a round that could not be
     * read, the hold stays.
     */
    void record(String reviewId, String head) {
        if (state == null) {
            return;
        }
        if (held) {
            state.markRoundLimit(reviewId, head);
        } else if (belowLimit) {
            release(reviewId);
        }
    }

    private void release(String reviewId) {
        try {
            state.clearRoundLimit(reviewId);
        } catch (RuntimeException unwritable) { // the next round below the limit clears it again
            LOG.errorf(unwritable, "Could not release the round limit hold of %s", reviewId);
        }
    }

    /** Whether the limit held this pull request since the last reset; a failed read is no hold, logged. */
    private boolean raised(String reviewId) {
        if (state == null) {
            return false;
        }
        try {
            return state.roundLimitRaised(reviewId);
        } catch (RuntimeException unreadable) { // the hold is read again on the next round; it never stops a post
            LOG.errorf(unreadable, "Could not read the round limit hold of %s -- posting without it", reviewId);
            return false;
        }
    }
}
