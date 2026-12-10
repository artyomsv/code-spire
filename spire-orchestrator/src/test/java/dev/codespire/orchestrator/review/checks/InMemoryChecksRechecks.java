package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The recheck store over the same rows as {@link InMemoryChecksWaits}, with the real one's guards: a move names the
 * round and the stage it observed, so only one claimant moves a skipped row to {@code reviving}. The sweep claims a
 * skipped row while its wait began within the recheck window, and every {@code reviving} one.
 */
class InMemoryChecksRechecks extends ChecksRecheckStore {

    private final InMemoryChecksWaits waits;
    /** How many revivals each caller claimed, as the compare-and-set answered. */
    int revivalsClaimed;

    InMemoryChecksRechecks(InMemoryChecksWaits waits) {
        this.waits = waits;
    }

    @Override
    public List<ChecksWait> skippedOn(UUID repositoryId, String head) {
        return waits.rows.values().stream()
                .filter(row -> row.stage() == Stage.SKIPPED && row.head().equals(head)
                        && row.repositoryId().equals(repositoryId))
                .toList();
    }

    @Override
    public List<ChecksWait> claimDue(int limit) {
        return waits.rows.values().stream().filter(row -> row.stage() == Stage.REVIVING || recheckDue(row)).toList();
    }

    @Override
    public boolean claimRevival(ChecksWait skipped) {
        boolean claimed = move(skipped, Stage.SKIPPED, Stage.REVIVING);
        if (claimed) revivalsClaimed++;
        return claimed;
    }

    @Override
    public void restoreSkipped(ChecksWait reviving) {
        move(reviving, Stage.REVIVING, Stage.SKIPPED);
    }

    @Override
    public void finishRevival(ChecksWait reviving) {
        move(reviving, Stage.REVIVING, Stage.REVIVED);
    }

    private boolean move(ChecksWait run, Stage from, Stage to) {
        ChecksWait row = waits.rows.get(run.reviewId());
        if (row == null || row.round() != run.round() || row.stage() != from) return false;
        waits.rows.put(run.reviewId(), row.at(to));
        return true;
    }

    private static boolean recheckDue(ChecksWait row) {
        return row.stage() == Stage.SKIPPED
                && row.waitingSince().isAfter(Instant.now().minus(ChecksWaitDecision.RECHECK_WINDOW));
    }
}
