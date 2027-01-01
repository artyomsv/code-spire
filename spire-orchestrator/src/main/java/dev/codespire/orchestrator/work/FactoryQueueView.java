package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The factory queue as a person sees it: the order {@link FactoryQueue} sends in, over the same rows and the same
 * counts.
 *
 * <p>A place is a forecast. {@link FactoryOrder#of} counts every row ahead as sent and still at work, so a run that ends,
 * new work or a longer wait can move an item forward or back.
 */
@ApplicationScoped
public class FactoryQueueView {

    static final String WAITING_FOR_SLOT = "waiting_for_slot";

    static final String NO_RUN_WORKER = "no_run_worker";

    /** Other hosts take work, and the one that has the build of this row does not. */
    static final String HOST_AWAY = "held_on_another_host";

    /**
     * Where one item stands in the line.
     *
     * @param position from 1, over every kind and every repository
     * @param waiting  how many rows are in the line
     * @param reason   {@link #WAITING_FOR_SLOT}, {@link #NO_RUN_WORKER} or {@link #HOST_AWAY}; derived at each read, never stored
     */
    public record Place(int position, int waiting, String reason) {
    }

    /**
     * The queue at one moment.
     *
     * @param slots   the build slots of the run workers, or null when no worker ever reported: nothing waits then
     * @param inUse   the slots taken; a {@code /fix} and a manual run do not wait, so this can be more than {@code slots}
     * @param waiting how many rows are in the line, the ones that the next pass can send included
     * @param places  the place of each item that has to wait, by item id
     */
    public record Shown(Long slots, int inUse, int waiting, Map<String, Place> places) {

        static Shown of(FactorySlots.Usage usage, Collection<FactoryOrder.Pending> pending) {
            if (!usage.isGated()) {
                return new Shown(null, usage.inUse(), pending.size(), Map.of());
            }
            List<FactoryOrder.Pending> order = FactoryOrder.of(pending, usage.byRepository(), usage.now());
            Map<String, Place> places = new HashMap<>();
            Set<String> seen = new HashSet<>();
            List<FactoryOrder.Pending> waiting = new ArrayList<>(order);
            FactorySlots.Usage left = usage;
            for (int index = 0; index < order.size(); index++) {
                FactoryOrder.Pending row = order.get(index);
                // The rule of the pass: a row that finds a free slot goes, and one whose workers have none does not hold back the
                // rows behind it. Only a row that goes takes a slot from them, on the worker that its claim would choose.
                boolean goes = left.free(row.needs()) > 0;
                if (goes) {
                    left = left.besides(waiting).afterOneFor(row.needs());
                    waiting.remove(row);
                }
                // An item stands where its first row stands.
                if (seen.add(row.workItemId()) && !goes) {
                    places.put(row.workItemId(), new Place(index + 1, order.size(), reasonOf(usage, row.needs())));
                }
            }
            return new Shown(usage.capacity(), usage.inUse(), order.size(), Map.copyOf(places));
        }

        private static String reasonOf(FactorySlots.Usage usage, SlotNeeds needs) {
            if (usage.hasNoWorker()) {
                return NO_RUN_WORKER;
            }
            return usage.isAway(needs.withoutImages()) ? HOST_AWAY : WAITING_FOR_SLOT;
        }
    }

    /** The counts and the waiting rows of one moment. Read apart, a row sent in between is in neither or in both. */
    public record Found(FactorySlots.Usage usage, List<FactoryOrder.Pending> pending) {

        Shown shown() {
            return Shown.of(usage, pending);
        }
    }

    @Inject
    ReadSnapshot snapshots;

    @Inject
    FactorySlots slots;

    /** For a caller that needs nothing else of the same moment. */
    public Found find() {
        return snapshots.read(this::findIn);
    }

    /** One read of the whole queue on a {@link ReadSnapshot}: a caller that shows many items reads it once for all of them. */
    public Found findIn(Connection c) throws SQLException {
        return new Found(slots.usage(c), FactoryQueueRows.pending(c));
    }
}
