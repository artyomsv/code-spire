package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import dev.codespire.orchestrator.work.SlotCount.Workers;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The line on the screens gives each slot to the worker that a claim would choose ({@link FactoryQueueView.Shown}). */
class FactoryQueueLineTest {

    private static final String DOCKER_A = "docker:TEST-a";
    private static final String DOCKER_B = "docker:TEST-b";
    private static final String CLUSTER = "kubernetes:TEST-runs";

    private static Worker worker(String id, String host, int partition) {
        return new Worker(id, 1, SlotCountTest.NOW.minusSeconds(1), false, List.of(partition), List.of(), host);
    }

    private static Pending waits(Kind kind, int number, String place) {
        return new Pending(kind, new UUID(1, number), "TEST-item-" + number, new UUID(0, 1),
                SlotCountTest.NOW.minus(Duration.ofMinutes(20L - number)), SlotNeeds.of(place));
    }

    private static Map<String, FactoryQueueView.Place> line(List<Worker> workers, Pending... rows) {
        return FactoryQueueView.Shown.of(SlotCount.of(new Workers(workers), List.of(), SlotCountTest.NOW), List.of(rows)).places();
    }

    private static FactoryQueueView.Place second() {
        return new FactoryQueueView.Place(2, 2, FactoryQueueView.WAITING_FOR_SLOT);
    }

    /** The two places are not equal, and both need the one slot of host A. The slot in the cluster is for neither. */
    @Test
    void twoPlacesThatNeedTheSameSlotDoNotBothGo() {
        List<Worker> workers = List.of(worker("TEST-1", DOCKER_A, 0), worker("TEST-2", CLUSTER, 1));

        assertEquals(Map.of("TEST-item-2", second()),
                line(workers, waits(Kind.CHECK, 1, DOCKER_A), waits(Kind.CHECK, 2, HostPlace.anyOf("DOCKER"))));
    }

    /** A row for any host takes a slot that a later row needs, when there is no other. */
    @Test
    void aRowForAnyHostTakesTheSlotOfTheOnlyWorker() {
        assertEquals(Map.of("TEST-item-2", second()), line(List.of(worker("TEST-1", DOCKER_A, 0)),
                waits(Kind.CONTINUATION, 1, null), waits(Kind.CONTINUATION, 2, DOCKER_A)));
    }

    /** With another worker it goes there, although the first one by id is the one that the later row needs. */
    @Test
    void aRowForAnyHostLeavesTheSlotThatALaterRowNeeds() {
        List<Worker> workers = List.of(worker("TEST-1", DOCKER_A, 0), worker("TEST-2", DOCKER_B, 1));

        assertEquals(Map.of(), line(workers, waits(Kind.CONTINUATION, 1, null), waits(Kind.CONTINUATION, 2, DOCKER_A)));
    }
}
