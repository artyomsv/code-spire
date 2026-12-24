package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.secrets.WithoutText;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jboss.logging.Logger;

/**
 * The stored answers of {@link WorkRunWorker} that the broker has not taken. They are tried again with each recovery, and by
 * every worker. A run that this worker finished stays in its hand until its answer is sent, and so does a publication of
 * which this worker does not know the end yet, so a drain does not say that nothing is left (artyomsv/code-spire#678). A
 * broker that stays away is ended by the time of the drain and by the stop after it: the answer is on the row, and the next
 * worker sends it.
 */
final class UnsentAnswers {

    private static final Logger LOG = Logger.getLogger(UnsentAnswers.class);

    private final WorkRunWorker worker;

    private final ActiveWork<String> active;

    /** Held while a row is read too: a run that is kept again meanwhile must not be let go for what the row said before. */
    private final Set<String> kept = new TreeSet<>();

    UnsentAnswers(WorkRunWorker worker, ActiveWork<String> active) {
        this.worker = worker;
        this.active = active;
    }

    /** For a caller that finished this run: until the answer is sent it stays in hand. */
    void sendOf(String runId) {
        try {
            send(runId::equals);
        } finally {
            keep(runId);
        }
    }

    /**
     * Each list ends at the first run whose answer the broker did not take: a broker that is away costs a wait or two, not
     * one for each answer. The rows come in another order each time, so one that is always refused holds no other back.
     */
    void send(Predicate<String> chosen) {
        try {
            send(chosen, worker.store.pendingResults(), worker.store::acknowledged);
            send(chosen, worker.declined.unreported(), worker.declined::reported);
        } finally {
            release();
        }
    }

    private <R extends RunResult> void send(Predicate<String> chosen, List<R> unsent, Consumer<R> sent) {
        String refused = null;
        for (R result : unsent) {
            if (!chosen.test(result.runId()) || active.contains(result.runId())) {
                continue;
            }
            if (refused != null && !refused.equals(result.runId())) {
                return;
            }
            if (worker.results.report(result)) {
                sent.accept(result);
            } else {
                refused = result.runId(); // Its end may still go: the ready of a run can be refused for good.
            }
        }
    }

    /** Called while the run is still in hand, so there is no moment in which a drain sees neither. */
    void keep(String runId) {
        synchronized (kept) {
            if (isUnsent(runId)) {
                kept.add(runId);
                worker.hand.owe(runId);
            }
        }
    }

    /** Also what another worker sent or took over: the row says so. */
    private void release() {
        synchronized (kept) {
            for (String runId : List.copyOf(kept)) {
                if (!isUnsent(runId)) {
                    kept.remove(runId);
                    worker.hand.paid(runId);
                }
            }
        }
    }

    /** Asked of the rows, because a pass reads only some of them. What cannot be read counts as unsent, and is asked again. */
    private boolean isUnsent(String runId) {
        try {
            return worker.store.isUnsent(runId);
        } catch (RuntimeException unread) {
            LOG.warnf(WithoutText.of(unread), "run %s: whether its answer is sent could not be read", runId);
            return true;
        }
    }
}
