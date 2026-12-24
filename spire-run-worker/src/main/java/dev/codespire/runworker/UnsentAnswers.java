package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.secrets.WithoutText;
import java.util.function.Predicate;
import org.jboss.logging.Logger;

/**
 * The stored answers of {@link WorkRunWorker} that the broker has not taken. They are tried again with each recovery, and by
 * every worker. One of a run that this worker finished stays in its hand meanwhile, so a drain does not say that nothing is
 * left (artyomsv/code-spire#678). A broker that stays away is ended by the time of the drain and by the stop after it: the
 * answer is on the row, and the next worker sends it.
 */
final class UnsentAnswers {

    private static final Logger LOG = Logger.getLogger(UnsentAnswers.class);

    private final WorkRunWorker worker;

    private final ActiveWork<String> active;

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

    void send(Predicate<String> chosen) {
        try {
            for (RunResult result : worker.store.pendingResults()) {
                if (isSent(chosen, result)) {
                    worker.store.acknowledged(result);
                }
            }
            for (var unanswered : worker.declined.unreported()) {
                if (isSent(chosen, unanswered)) {
                    worker.declined.reported(unanswered);
                }
            }
        } finally {
            release();
        }
    }

    private boolean isSent(Predicate<String> chosen, RunResult result) {
        return chosen.test(result.runId()) && !active.contains(result.runId()) && worker.results.report(result);
    }

    /** Called while the run is still in hand, so there is no moment in which a drain sees neither. */
    void keep(String runId) {
        if (isUnsent(runId)) {
            worker.hand.owe(runId);
        }
    }

    /** Also what another worker sent: the row says so. */
    private void release() {
        for (String runId : worker.hand.owed()) {
            if (!isUnsent(runId)) {
                worker.hand.paid(runId);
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
