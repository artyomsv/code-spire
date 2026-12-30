package dev.codespire.orchestrator.work;

/**
 * A head no review looks at: its checks failed, it conflicts with its base, or both.
 *
 * @param evidence the counted failures and whether they locate work for a repair
 * @param sameModel whether the fix shares the review's model
 * @param base what to merge before fixing the head, or null
 */
record WorkReviewCheckRepair(String reviewId, WorkReviewChecks.Evidence evidence, boolean sameModel, WorkReviewFixRows.Base base,
                             Cause cause) {
    /** Why no review looks at the head: failed checks ended it, or it waits for checks a conflict keeps from starting. */
    enum Cause { CHECKS_FAILED, CONFLICT_WAIT }

    /** Whether the head has room: yes; no, a Recheck may not replace its round; no, it had its round; no, one merged this base commit. */
    enum Place { FREE, HELD, MADE, TRIED }

<<<<<<< HEAD
    /** A complete read with no located work. A conflict or a related code clue still needs its repair. */
    boolean externalOnly() {
        return base == null && cause == Cause.CHECKS_FAILED && evidence.outcome() == WorkReviewChecks.Outcome.UNLOCATED
                && !evidence.retryable() && !evidence.targets().isEmpty()
                && evidence.targets().stream().allMatch(target -> target.cause().external());
=======
    boolean conflicts() {
        return WorkReviewFixRows.conflicts(base);
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
    }

    boolean checksLocated() {
        return evidence.outcome() == WorkReviewChecks.Outcome.READY && !evidence.targets().isEmpty();
    }

    /** Whether a batch can start: the head is free, and there is something to repair. */
    boolean startsAt(Place place) {
        return place == Place.FREE && (conflicts() || checksLocated());
    }

    /** Why the item is handed over when {@link #startsAt} says no. */
    String reasonAt(Place place) {
        if (externalOnly()) return "review_fix_checks_external";
        if (place == Place.TRIED) return "review_fix_conflict_already_tried";
        if (place == Place.MADE || place == Place.HELD && checksLocated()) return "review_fix_already_made";
        return switch (evidence.outcome()) {
            case UNLOCATED -> "review_fix_checks_unlocated";
            case RERUN_REFUSED -> "review_fix_checks_rerun_refused";
            case NOT_RESTARTED -> "review_fix_checks_not_restarted";
            case READY, INSUFFICIENT -> "review_fix_checks_insufficient";
        };
    }
}
