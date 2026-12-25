package dev.codespire.orchestrator.work;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Sends the waiting factory work: checks, builds, specifications and plans ({@link FactoryOrder}), while the run
 * workers have a free slot ({@link FactorySlots}).
 *
 * <p>A pass counts the slots once and only plans with that number. The claim of each row counts again under the lock
 * and decides, so two orchestrators may run a pass at the same time: a claim whose row is no longer the first one by the
 * new counts, or because a row came that goes before it, takes nothing. The first claim that finds no slot ends the sending: every row behind it would go out of
 * order.
 */
@ApplicationScoped
public class FactoryQueue {

    private static final Logger LOG = Logger.getLogger(FactoryQueue.class);

    @Inject
    FactoryQueueRows rows;

    @Inject
    FactoryQueueView view;

    @Inject
    WorkVerifyDispatcher checks;

    @Inject
    WorkRunDispatcher builds;

    @Inject
    WorkPrepareDispatcher drafts;

    @Inject
    FactoryQueueNotices notices;

    @Inject
    WorkTopic topic;

    @Scheduled(every = "${spire.work-run-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void pass() {
        try {
            sendWaiting();
        } finally {
            notices.tell();
        }
    }

    private void sendWaiting() {
        rows.rearmNeverRan();
        rows.checksWithoutCommands().forEach(this::settle);
        FactoryQueueView.Found found = view.find();
        FactorySlots.Usage usage = found.usage();
        notices.found(usage, found.pending());
        FactoryOrder order = new FactoryOrder(found.pending(), usage.byRepository(), usage.now());
        send(order, usage.free());
        // These wait for a slot. One that is stale, or that has no commands after all, does not have to. A build and a
        // draft would ask the tracker and the forge first, so they wait for their turn.
        order.left().stream().filter(row -> row.kind() == FactoryOrder.Kind.CHECK).map(FactoryOrder.Pending::attemptId)
                .forEach(this::settle);
    }

    private void send(FactoryOrder order, long freeSlots) {
        Supplier<KnownPartitions> askedInThisPass = topic.forOnePass();
        long free = freeSlots;
        try {
            while (free > 0) {
                Optional<FactoryOrder.Pending> next = order.next();
                if (next.isEmpty()) {
                    return;
                }
                FactoryOrder.Pending row = next.get();
                if (isSent(row, new FactoryTurn(row.attemptId(), now -> order.isStillFirst(row, now), askedInThisPass))) {
                    order.holds(row);
                    free--;
                }
            }
        } catch (NoFreeSlot taken) {
            LOG.debug("the slots changed while this pass was sending; the next pass goes on");
        }
    }

    /** One row that fails must not hold back the ones behind it. */
    private boolean isSent(FactoryOrder.Pending row, FactoryTurn turn) {
        try {
            return switch (row.kind()) {
                case CHECK -> checks.dispatch(turn);
                case CONTINUATION, FIRST_BUILD -> builds.dispatch(turn);
                case DRAFT -> drafts.dispatch(turn);
            };
        } catch (NoFreeSlot taken) {
            throw taken;
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "%s %s could not be sent; the next pass tries again", row.kind(), row.attemptId());
            return false;
        }
    }

    private void settle(UUID check) {
        try {
            checks.settle(check);
        } catch (RuntimeException failure) {
            LOG.errorf(failure, "check %s could not be settled; the next pass tries again", check);
        }
    }
}
