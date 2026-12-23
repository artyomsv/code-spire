package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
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

    /**
     * Where one item stands in the line.
     *
     * @param position from 1, over every kind and every repository
     * @param waiting  how many rows are in the line
     * @param reason   {@link #WAITING_FOR_SLOT} or {@link #NO_RUN_WORKER}; derived at each read, never stored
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
            String reason = usage.hasNoWorker() ? NO_RUN_WORKER : WAITING_FOR_SLOT;
            Map<String, Place> places = new HashMap<>();
            Set<String> seen = new HashSet<>();
            for (int index = 0; index < order.size(); index++) {
                String item = order.get(index).workItemId();
                // An item stands where its first row stands. The first rows find a free slot in the next pass, so they
                // do not wait for one.
                if (seen.add(item) && index >= usage.free()) {
                    places.put(item, new Place(index + 1, order.size(), reason));
                }
            }
            return new Shown(usage.capacity(), usage.inUse(), order.size(), Map.copyOf(places));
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
