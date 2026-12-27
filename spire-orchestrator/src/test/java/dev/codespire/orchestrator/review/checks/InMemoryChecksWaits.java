package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The admission table in memory, with the real one's guards: registration never replaces a row of the same or a later
 * round, a claim moves only a waiting row of the same round, every later change names the round and the stage it
 * observed, and a completed outcome stays in its terminal stage. Every method the gate, the resolver and the outcomes
 * reach is overridden; the real ones open a database. The sweep claims every waiting or claimed row, and an admitted
 * one once its grace has passed.
 */
class InMemoryChecksWaits extends ChecksWaitStore {

    private static final Set<Stage> DUE = Set.of(Stage.WAITING, Stage.STARTING, Stage.STARTING_UNFINISHED, Stage.SKIPPING);
    private static final Set<Stage> WAITING = Set.of(Stage.ADMITTED, Stage.WAITING);
    /** One row per review; package-private so the recheck store in memory (InMemoryChecksRechecks) shares it. */
    final Map<String, ChecksWait> rows = new LinkedHashMap<>();
    /** When the read that found the row's pull request ended began, by review ({@link ChecksWaitEnds}). */
    private final Map<String, Instant> ended = new HashMap<>();
    private long asked;
    /** The review's current round, as the aggregate counts it; the real store reads event_log in the same statement. */
    java.util.function.IntSupplier currentRound = () -> Integer.MIN_VALUE;
    /** Fails the next registration once, as a lost database would after the aggregate accepted the run. */
    RuntimeException registerFailure;
    /** Runs once at the start of the next completion; it may throw, as a crash before the claim completes would. */
    Runnable duringFinish;
    /** The repository's "Wait for" when a claim is made; the real store reads it in the claim's statement. */
    PullRequestLander.CheckScope repositoryScope = PullRequestLander.CheckScope.REQUIRED;
    /** The rounds a review was shown waiting for, in order. */
    final List<Integer> shownWaiting = new ArrayList<>();

    /** A run recorded already waiting: a test's shortcut past admission and readying. */
    void startWaiting(ChecksWait wait) {
        register(wait.at(Stage.WAITING));
    }

    @Override
    public void register(ChecksWait wait) {
        if (registerFailure != null) {
            RuntimeException failure = registerFailure;
            registerFailure = null;
            throw failure;
        }
        ChecksWait row = rows.get(wait.reviewId());
        if (row != null && row.round() >= wait.round()) return;
        rows.put(wait.reviewId(), wait);
        ended.remove(wait.reviewId());
    }

    @Override
    public boolean ready(ChecksWait.Run run) {
        ChecksWait row = rows.get(run.reviewId());
        if (row == null || row.round() != run.round() || !row.head().equals(run.head()) || row.stage() != Stage.ADMITTED
                || !isCurrent(row)) {
            return false;
        }
        rows.put(run.reviewId(), row.at(Stage.WAITING));
        headersStarted.add(run.round());
        shownWaiting.add(run.round());
        return true;
    }

    @Override
    public int admittedRound(String reviewId) {
        ChecksWait row = rows.get(reviewId);
        return row == null ? 0 : row.round();
    }

    @Override
    public boolean markWaiting(String reviewId, int round) {
        ChecksWait row = rows.get(reviewId);
        boolean waiting = row != null && row.round() == round && row.stage() == Stage.WAITING && isCurrent(row);
        if (waiting) shownWaiting.add(round);
        return waiting;
    }

    @Override
    public boolean claim(ChecksWait claimed) {
        ChecksWait row = rows.get(claimed.reviewId());
        if (row == null || row.round() != claimed.round() || row.stage() != Stage.WAITING || !isCurrent(row)) return false;
        if (ended.containsKey(claimed.reviewId())) return false;
        rows.put(claimed.reviewId(), claimed);
        return true;
    }

    /** Overridden: the real one opens a database. */
    @Override
    public boolean claim(ChecksWait claimed, PullRequestLander.CheckScope asked) {
        if (asked != null && asked != repositoryScope) return false;
        return claim(claimed);
    }

    @Override
    public void finish(ChecksWait claimed) {
        if (duringFinish != null) {
            Runnable once = duringFinish;
            duringFinish = null;
            once.run();
        }
        ChecksWait row = rows.get(claimed.reviewId());
        if (row == null || row.round() != claimed.round() || row.stage() != claimed.stage()) return;
        Stage done = switch (claimed.stage()) {
            case STARTING_UNFINISHED -> Stage.TIMED_OUT;
            case SKIPPING -> Stage.SKIPPED;
            default -> Stage.STARTED;
        };
        rows.put(claimed.reviewId(), row.at(done));
    }

    @Override
    public void drop(ChecksWait observed) {
        ChecksWait row = rows.get(observed.reviewId());
        if (row != null && row.round() == observed.round() && row.stage() == observed.stage()) {
            rows.remove(observed.reviewId());
            ended.remove(observed.reviewId());
        }
    }

    /** The marks of these rows; each time is later than the one before, as the database's clock gives them. */
    ChecksWaitEnds ends() {
        return new ChecksWaitEnds() {
            @Override
            public Instant now() {
                return Instant.EPOCH.plusSeconds(++asked);
            }

            @Override
            public void ended(ChecksWait.Run run, Instant began) {
                if (waits(run)) ended.merge(run.reviewId(), began, (old, read) -> read.isAfter(old) ? read : old);
            }

            @Override
            public void open(ChecksWait.Run run, Instant began) {
                if (waits(run)) ended.computeIfPresent(run.reviewId(), (id, mark) -> mark.isBefore(began) ? null : mark);
            }
        };
    }

    private boolean waits(ChecksWait.Run run) {
        ChecksWait row = rows.get(run.reviewId());
        return row != null && row.round() == run.round() && row.stage() == Stage.WAITING;
    }

    @Override
    public java.util.Optional<Hold> holdOn(String reviewId, String head) {
        ChecksWait row = rows.get(reviewId);
        boolean held = row != null && row.head().equals(head)
                && (row.stage() == Stage.STARTING_UNFINISHED || row.stage() == Stage.TIMED_OUT);
        return held ? java.util.Optional.of(new Hold(row.round(), null)) : java.util.Optional.empty();
    }

    /** Whether this very run started, or is starting, before its checks finished. */
    boolean startedUnfinished(ChecksWait.Run run) {
        return holdOn(run.reviewId(), run.head()).filter(hold -> hold.round() == run.round()).isPresent();
    }

    @Override
    public boolean isWaiting(String reviewId) {
        ChecksWait row = rows.get(reviewId);
        return row != null && WAITING.contains(row.stage());
    }

    @Override
    public List<ChecksWait> waitingOn(UUID repositoryId, String head) {
        return rows.values().stream()
                .filter(row -> row.stage() == Stage.WAITING && row.head().equals(head)
                        && row.repositoryId().equals(repositoryId))
                .toList();
    }

    @Override
    public List<ChecksWait> claimDue(int limit) {
        return rows.values().stream().filter(row -> DUE.contains(row.stage()) || graceOver(row)).toList();
    }

    /** An admitted row is due once its grace has passed, as next_read_at is in the real table. */
    private static boolean graceOver(ChecksWait row) {
        return row.stage() == Stage.ADMITTED
                && !java.time.Instant.now().isBefore(row.waitingSince().plus(ChecksWaitDecision.GRACE));
    }

    /** The runs whose header was set up as they were made ready, by round. */
    final List<Integer> headersStarted = new ArrayList<>();

    /** Ages the review's row, as time passing would. */
    void age(String reviewId, java.time.Duration by) {
        ChecksWait row = rows.get(reviewId);
        rows.put(reviewId, new ChecksWait(row.reviewId(), row.repositoryId(), row.head(), row.round(), row.untrusted(),
                row.waitingSince().minus(by), row.stage(), row.failedChecks()));
    }

    /** Unset ({@code MIN_VALUE}), every row counts as current, as for a store test with no aggregate. */
    private boolean isCurrent(ChecksWait row) {
        int current = currentRound.getAsInt();
        return current == Integer.MIN_VALUE || current == row.round();
    }

    /** The review's row, or null. */
    ChecksWait rowOf(String reviewId) {
        return rows.get(reviewId);
    }
}
