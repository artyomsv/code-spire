package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.settings.AutomaticRestart;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The recheck store over the same rows as {@link InMemoryChecksWaits}, with the real one's guards: a move names the
 * round and the stage it observed, so only one claimant moves a skipped row to {@code reviving}. The sweep claims a
 * skipped row while its wait began within the recheck window, and every {@code reviving} one.
 */
class InMemoryChecksRechecks extends ChecksRecheckStore {

    private final InMemoryChecksWaits waits;
    /** The Automatic restart settings the sweep reads skipped rows under. */
    Supplier<Optional<AutomaticRestart>> values = () -> Optional.of(AutomaticRestart.DEFAULT);
    /** How many revivals each caller claimed, as the compare-and-set answered. */
    int revivalsClaimed;
    /** Each review's fixed start mode while its row is reviving, as the revival_waits column. */
    private final Map<String, Boolean> startModes = new HashMap<>();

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
    public void recordStartMode(ChecksWait reviving, boolean waitsForChecks) {
        ChecksWait row = waits.rows.get(reviving.reviewId());
        if (row != null && row.round() == reviving.round() && row.stage() == Stage.REVIVING) {
            startModes.put(reviving.reviewId(), waitsForChecks);
        }
    }

    @Override
    public Optional<Boolean> startModeOf(ChecksWait reviving) {
        ChecksWait row = waits.rows.get(reviving.reviewId());
        boolean claimed = row != null && row.round() == reviving.round() && row.stage() == Stage.REVIVING;
        return claimed ? Optional.ofNullable(startModes.get(reviving.reviewId())) : Optional.empty();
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
        startModes.remove(run.reviewId());
        return true;
    }

    private boolean recheckDue(ChecksWait row) {
        return row.stage() == Stage.SKIPPED && values.get().filter(AutomaticRestart::skipped)
                .filter(now -> row.waitingSince().isAfter(Instant.now().minus(now.window()))).isPresent();
    }
}
