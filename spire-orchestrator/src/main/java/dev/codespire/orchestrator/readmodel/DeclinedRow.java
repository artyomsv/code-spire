package dev.codespire.orchestrator.readmodel;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Which rows of a findings column are the declined finding (round-aware re-review, slice 3). By its thread whenever a
 * row carries it, so another finding at the same place is never closed with it (review of PR #538). Only when no row
 * carries the thread (a finding of the latest round, whose thread is joined at read time) by place and severity: the
 * thread's own place, and one row per column, since two findings may share a line.
 */
record DeclinedRow(String threadRef, String loc, String sev, boolean byThread) {

    static DeclinedRow of(ReviewProjection.Declined declined, String sev, List<ReviewDetail.FindingView> all,
                          String threadLoc) {
        boolean byThread = all.stream().anyMatch(v -> declined.threadRef().equals(v.threadRef()));
        return new DeclinedRow(declined.threadRef(), threadLoc, sev, byThread);
    }

    /** A fresh matcher for one column: by place it matches its first row only. */
    Predicate<ReviewDetail.FindingView> matcher() {
        if (byThread) {
            return v -> threadRef.equals(v.threadRef());
        }
        AtomicBoolean taken = new AtomicBoolean();
        return v -> v.threadRef() == null && loc.equals(v.loc()) && sev.equals(v.sev()) && taken.compareAndSet(false, true);
    }
}
