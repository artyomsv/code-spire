package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.work.SlotCount.Worker;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Which workers at work give slots. */
final class SlotGivers {

    private SlotGivers() {
    }

    /**
     * The workers that give slots, each with the partitions it owns. A partition belongs to the worker that was seen last of
     * those that name it: a dead worker's status still counts for a while after the broker gave its partitions away. While
     * one worker owns a partition, one that owns none gives no slots, because no command can be sent to it. The same is so
     * beside a worker of an older version: that one does not say which partitions it owns, so it may own them all.
     */
    static Map<String, List<Integer>> partitionsOf(Collection<Worker> atWork) {
        List<Worker> withSlots = atWork.stream().filter(worker -> worker.slots() > 0)
                .sorted(Comparator.comparing(Worker::seenAt).reversed().thenComparing(Worker::id)).toList();
        Map<Integer, String> owners = new HashMap<>();
        for (Worker worker : withSlots) {
            if (worker.partitions() != null) {
                worker.partitions().forEach(partition -> owners.putIfAbsent(partition, worker.id()));
            }
        }
        boolean isOneOlder = withSlots.stream().anyMatch(worker -> worker.partitions() == null);
        Map<String, List<Integer>> givers = new HashMap<>();
        for (Worker worker : withSlots) {
            List<Integer> owned = owners.keySet().stream().filter(partition -> worker.id().equals(owners.get(partition))).sorted().toList();
            boolean mayOwnSome = owners.isEmpty() && (worker.partitions() == null || !isOneOlder);
            if (mayOwnSome || !owned.isEmpty()) {
                givers.put(worker.id(), owned);
            }
        }
        return givers;
    }
}
