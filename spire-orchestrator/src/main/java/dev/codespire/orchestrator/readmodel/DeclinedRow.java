package dev.codespire.orchestrator.readmodel;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Which rows of a findings column are the declined finding (round-aware re-review, slice 3). By its thread whenever a
 * row carries it, so another finding at the same place is never closed with it (review of PR #538). Only a reply
 * withdrawal may fall back to place and severity, when no row carries the thread: it can withdraw a finding of the
 * latest round, whose thread is joined only at read time. Then the thread's own place, and one row per column, since
 * two findings may share a line. A reconcile or resolved-thread decline judged a prior finding, which carries its
 * thread; its verdict already took it out of the carried findings, so a row at its place is another finding.
 */
record DeclinedRow(String threadRef, String loc, String sev, Mode mode) {

    /** How the rows are matched. */
    enum Mode { THREAD, PLACE, NONE }

    static DeclinedRow of(ReviewProjection.Declined declined, String sev, List<ReviewDetail.FindingView> all,
                          String threadLoc) {
        boolean byThread = all.stream().anyMatch(v -> declined.threadRef().equals(v.threadRef()));
        Mode mode = byThread ? Mode.THREAD
                : declined.decline().source() == dev.codespire.contract.review.Decline.Source.REPLY ? Mode.PLACE
                : Mode.NONE;
        return new DeclinedRow(declined.threadRef(), threadLoc, sev, mode);
    }

    /** A fresh matcher for one column: by place it matches its first row only. */
    Predicate<ReviewDetail.FindingView> matcher() {
        if (mode == Mode.THREAD) {
            return v -> threadRef.equals(v.threadRef());
        }
        if (mode == Mode.NONE) {
            return v -> false;
        }
        AtomicBoolean taken = new AtomicBoolean();
        return v -> v.threadRef() == null && loc.equals(v.loc()) && sev.equals(v.sev()) && taken.compareAndSet(false, true);
    }
}
