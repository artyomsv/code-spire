package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.secrets.WithoutText;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The stored results of {@link WorkVerifyWorker} that the broker has not taken: what {@link UnsentAnswers} is for a build. A
 * check that this worker ran stays in its hand until its result is sent, and one whose result could not be stored stays
 * there until the recovery has ended it. The result of a check that this worker took over is not kept: any worker sends it.
 */
final class UnsentChecks {

    private static final Logger LOG = Logger.getLogger(UnsentChecks.class);

    private final WorkVerifyWorker worker;

    /** The names of the kept checks in the hand. Held while a row is read too, as in {@link UnsentAnswers}. */
    private final Map<UUID, String> kept = new TreeMap<>();

    UnsentChecks(WorkVerifyWorker worker) {
        this.worker = worker;
    }

    /** Called while the command is still in hand, so there is no moment in which a drain sees neither. */
    void keep(RunCommand.VerifyWork check) {
        synchronized (kept) {
            if (isOpen(check.attemptId())) {
                String name = "check " + check.attemptId() + " of " + check.runId();
                kept.put(check.attemptId(), name);
                worker.hand.owe(name);
            }
        }
    }

    /** It ends at the first that is not taken. The rows come in another order each time, as in {@link UnsentAnswers}. */
    void send() {
        try {
            for (RunVerification.RunWorkVerified result : worker.store.unsent()) {
                if (!worker.reporter.report(result)) {
                    return;
                }
                worker.store.sent(result.verification().attemptId());
            }
        } finally {
            release();
        }
    }

    /** Also what another worker sent: the row says so. */
    private void release() {
        synchronized (kept) {
            for (UUID attempt : List.copyOf(kept.keySet())) {
                if (!isOpen(attempt)) {
                    worker.hand.paid(kept.remove(attempt));
                }
            }
        }
    }

    /** What cannot be read counts as open, and is asked again. */
    private boolean isOpen(UUID attempt) {
        try {
            return worker.store.isOpen(attempt);
        } catch (RuntimeException unread) {
            LOG.warnf(WithoutText.of(unread), "verify %s: whether its result is sent could not be read", attempt);
            return true;
        }
    }
}
