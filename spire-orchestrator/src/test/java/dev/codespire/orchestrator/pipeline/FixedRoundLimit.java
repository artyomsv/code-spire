package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.settings.ReviewRoundLimit;

/** A round limit setting for saga tests (slice 4): {@link #limit}, no limit by default; it opens no database. */
class FixedRoundLimit extends ReviewRoundLimit {

    int limit = ReviewRound.NO_LIMIT;

    @Override
    public int current() {
        return limit;
    }
}
