package dev.codespire.orchestrator.work;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * Sends the waiting factory work: checks, builds, specifications and plans ({@link FactoryOrder}), while the run
 * workers have a free slot ({@link FactorySlots}).
 *
 * <p>A pass counts the slots once and only plans with that number. The claim of each row counts again under the lock
 * and decides, so two orchestrators may run a pass at the same time: a claim whose row is no longer the first one by the
 * new counts, or because a row came that goes before it, takes nothing. The first claim that finds no slot ends the sending: every row behind it would go out of
 * order.
 *
 * <p>A row whose build can be read on some hosts only waits for a slot there, and the rows behind it go on: those hosts can be
 * busy or away for hours. {@link WorkHostWait} ends the wait for one that stays away.
 */
@ApplicationScoped
public class FactoryQueue {

    private static final Logger LOG = Logger.getLogger(FactoryQueue.class);

    @Inject
    FactoryQueueRows rows;

    @Inject
    WorkStarts starts;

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

    @Inject
    WorkHostWait hostWait;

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
        starts.fill();
        FactoryQueueView.Found found = view.find();
        FactorySlots.Usage usage = found.usage();
        notices.found(usage, found.pending());
        FactoryOrder order = new FactoryOrder(found.pending(), usage.byRepository(), usage.now());
        List<FactoryOrder.Pending> passedBy = new ArrayList<>();
        send(order, usage, passedBy);
        // These wait for a slot. One that is stale, or that has no commands after all, does not have to. A build and a
        // draft would ask the tracker and the forge first, so they wait for their turn.
        Stream.concat(order.left().stream(), passedBy.stream()).filter(row -> row.kind() == FactoryOrder.Kind.CHECK)
                .map(FactoryOrder.Pending::attemptId).forEach(this::settle);
        hostWait.pass(found);
    }

    /** @param passedBy gets the rows that no host with a free slot can read */
    private void send(FactoryOrder order, FactorySlots.Usage usage, List<FactoryOrder.Pending> passedBy) {
        Supplier<KnownPartitions> askedInThisPass = topic.forOnePass();
        Set<String> full = new HashSet<>();
        long free = usage.free();
        try {
            while (free > 0) {
                Optional<FactoryOrder.Pending> next = order.next();
                if (next.isEmpty()) {
                    return;
                }
                FactoryOrder.Pending row = next.get();
                // Before the tracker and the forge are asked. Of the hosts that this pass filled only a claim knows it.
                if (usage.free(row.place()) == 0) {
                    order.passedBy(row);
                    passedBy.add(row);
                } else if (full.contains(row.place())) {
                    passedBy.add(row);
                } else if (isSent(row, new FactoryTurn(row.attemptId(), now -> order.isStillFirst(row, now), askedInThisPass, row.place()), full)) {
                    order.holds(row);
                    free--;
                }
            }
        } catch (NoFreeSlot taken) {
            LOG.debug("the slots changed while this pass was sending; the next pass goes on");
        }
    }

    /** One row that fails must not hold back the ones behind it. {@code full} gets the place that its claim found no room on. */
    private boolean isSent(FactoryOrder.Pending row, FactoryTurn turn, Set<String> full) {
        try {
            return switch (row.kind()) {
                case CHECK -> checks.dispatch(turn);
                case CONTINUATION, FIRST_BUILD -> builds.dispatch(turn);
                case DRAFT -> drafts.dispatch(turn);
            };
        } catch (NoFreeSlot taken) {
            throw taken;
        } catch (NoRoomOnItsHost waits) {
            if (row.place() != null) { // Null here: the claim knew more than the row, and other rows without a place can go.
                full.add(row.place());
            }
            return false;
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
