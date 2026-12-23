package dev.codespire.orchestrator.work;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Sends the waiting factory work: checks, builds, specifications and plans ({@link FactoryOrder}), while the run
 * workers have a free slot ({@link FactorySlots}).
 *
 * <p>A pass counts the slots once and only plans with that number. The claim of each row counts again under the lock
 * and decides, so two orchestrators may run a pass at the same time.
 */
@ApplicationScoped
public class FactoryQueue {

    private static final Logger LOG = Logger.getLogger(FactoryQueue.class);

    @Inject
    FactoryQueueRows rows;

    @Inject
    FactorySlots slots;

    @Inject
    WorkVerifyDispatcher checks;

    @Inject
    WorkRunDispatcher builds;

    @Inject
    WorkPrepareDispatcher drafts;

    @Scheduled(every = "${spire.work-run-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void pass() {
        rows.rearmNeverRan();
        for (UUID attempt : rows.checksWithoutCommands()) {
            isSent(new FactoryOrder.Pending(FactoryOrder.Kind.CHECK, attempt, null, null));
        }
        FactorySlots.Usage usage = slots.usage();
        int free = usage.free();
        for (FactoryOrder.Pending row : FactoryOrder.of(rows.pending(), usage.byRepository(), usage.now())) {
            // A build or a draft asks the tracker and the forge before its claim, so none is tried without a slot. A
            // check asks nobody, and its claim answers one that turns out to need no slot.
            if (free <= 0 && row.kind() != FactoryOrder.Kind.CHECK) {
                continue;
            }
            if (isSent(row)) {
                free--;
            }
        }
    }

    /** One row that fails must not hold back the ones behind it. */
    private boolean isSent(FactoryOrder.Pending row) {
        try {
            return switch (row.kind()) {
                case CHECK -> checks.dispatch(row.attemptId());
                case CONTINUATION, FIRST_BUILD -> builds.dispatch(row.attemptId());
                case DRAFT -> drafts.dispatch(row.attemptId());
            };
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "%s %s could not be sent; the next pass tries again", row.kind(), row.attemptId());
            return false;
        }
    }
}
