package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One review's restart row in memory, with the real store's guards: a row is replaced only by a later round's, and a
 * move names the round and the state it observed. Every method is overridden; the real one opens a database.
 */
class InMemoryRestarts extends ReviewRestartStore {

    final Set<String> spentHeads = new HashSet<>();
    ReviewRestart row;
    EndReason reason;
    Boolean startsWaiting;
    Duration putOffBy;
    RuntimeException failure;
    int forgotten;

    @Override
    public Optional<ReviewRestart> find(String reviewId) {
        if (failure != null) throw failure;
        return Optional.ofNullable(row);
    }

    @Override
    public boolean schedule(ReviewRestart restart) {
        return replace(restart, State.SCHEDULED, null);
    }

    @Override
    public boolean scheduleSafety(ReviewRestart restart) {
        if (spentHeads.contains(restart.head()) || !schedule(restart)) return false;
        return spentHeads.add(restart.head());
    }

    @Override
    public void scheduleEnded(ReviewRestart restart, EndReason ended) {
        replace(restart, State.ENDED, ended);
    }

    private boolean replace(ReviewRestart restart, State state, EndReason ended) {
        if (row != null && row.round() >= restart.round()) return false;
        row = at(restart, state);
        reason = ended;
        startsWaiting = null;
        return true;
    }

    @Override
    public List<ReviewRestart> claimDue(int limit) {
        return claimed(State.SCHEDULED, State.STARTING);
    }

    @Override
    public List<ReviewRestart> claimUnfinished(int limit) {
        return claimed(State.STARTING);
    }

    private List<ReviewRestart> claimed(State... states) {
        if (row == null || !List.of(states).contains(row.state())) return List.of();
        row = at(row, State.STARTING);
        return List.of(row);
    }

    @Override
    public void recordStartMode(ReviewRestart starting, boolean waits) {
        if (stands(starting, State.STARTING)) startsWaiting = waits;
    }

    @Override
    public Optional<Boolean> startModeOf(ReviewRestart starting) {
        return stands(starting, State.STARTING) ? Optional.ofNullable(startsWaiting) : Optional.empty();
    }

    @Override
    public void putOff(ReviewRestart starting, Duration interval) {
        if (!stands(starting, State.STARTING)) return;
        row = at(row, State.SCHEDULED);
        putOffBy = interval;
    }

    @Override
    public void finish(ReviewRestart starting) {
        if (stands(starting, State.STARTING)) row = at(row, State.STARTED);
    }

    @Override
    public boolean end(ReviewRestart observed, EndReason ended) {
        if (!stands(observed, observed.state())) return false;
        row = at(row, State.ENDED);
        reason = ended;
        return true;
    }

    @Override
    public List<ReviewRestart> endScheduled(EndReason ended) {
        return row != null && row.state() == State.SCHEDULED && end(row, ended) ? List.of(row) : List.of();
    }

    @Override
    public void forget(String reviewId) {
        row = null;
        forgotten++;
    }

    private boolean stands(ReviewRestart run, State state) {
        return row != null && row.round() == run.round() && row.state() == state;
    }

    private static ReviewRestart at(ReviewRestart run, State state) {
        return new ReviewRestart(run.failure(), run.number(), run.since(), run.dueAt(), state);
    }
}
