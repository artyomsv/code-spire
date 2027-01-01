package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.SlotCountTest.RUN;
import static dev.codespire.orchestrator.work.SlotCountTest.load;
import static dev.codespire.orchestrator.work.SlotCountTest.open;
import static dev.codespire.orchestrator.work.SlotCountTest.worker;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.work.SlotCount.Holder;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import dev.codespire.orchestrator.work.SlotCount.Workers;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The topic was made again with fewer partitions, and a worker's last status still names the old ones. */
class KnownPartitionsTest {

    private static final KnownPartitions THREE = new KnownPartitions(3);

    private static FactorySlots.Usage count(KnownPartitions known, List<Worker> workers, Holder... open) {
        return SlotCount.of(new Workers(workers).within(known), List.of(open), SlotCountTest.NOW);
    }

    @Test
    void aPartitionThatIsGoneIsNotChosen() {
        FactorySlots.Usage usage = count(THREE, List.of(worker("TEST-a", 1, List.of(2, 3, 7))));

        for (int run = 0; run < 50; run++) {
            assertEquals(new RunTarget("TEST-a", 2), THREE.target(usage, "TEST-" + run));
        }
    }

    @Test
    void aWorkerWithNoPartitionLeftGivesNoSlots() {
        FactorySlots.Usage usage = count(THREE, List.of(worker("TEST-stale", 4, List.of(7)), worker("TEST-b", 1, List.of(0))));

        assertEquals(1, usage.capacity());
        assertEquals(new RunTarget("TEST-b", 0), THREE.target(usage, RUN));
    }

    /** Named also then: the producer picks from the key with its own, older number of partitions. */
    @Test
    void withNoWorkerToChooseTheCommandGoesToAPartitionThatIsThere() {
        FactorySlots.Usage usage = count(THREE, List.of(worker("TEST-stale", 4, List.of(7))));

        List<RunTarget> targets = IntStream.range(0, 50).mapToObj(run -> THREE.target(usage, "TEST-" + run)).toList();

        targets.forEach(target -> assertNull(target.workerId()));
        assertEquals(List.of(0, 1, 2), targets.stream().map(RunTarget::partition).distinct().sorted().toList());
    }

    /** A number that is kept could be older than the topic. No answer is kept, because each question to a silent broker takes its time. */
    @Test
    void onePassKeepsOnlyThatTheBrokerWasSilent() {
        List<KnownPartitions> answers = new ArrayList<>(List.of(THREE, new KnownPartitions(1), KnownPartitions.UNKNOWN, THREE));
        WorkTopic topic = new WorkTopic() {
            @Override
            KnownPartitions partitions() {
                return answers.removeFirst();
            }
        };
        Supplier<KnownPartitions> pass = topic.forOnePass();

        assertEquals(List.of(THREE, new KnownPartitions(1), KnownPartitions.UNKNOWN, KnownPartitions.UNKNOWN),
                List.of(pass.get(), pass.get(), pass.get(), pass.get()));
        assertEquals(THREE, topic.forOnePass().get(), "the next pass asks again");
    }

    @Test
    void withNoAnswerTheKeyDecidesAndNoWorkerIsNamed() {
        List<Worker> workers = List.of(worker("TEST-a", 1, List.of(7)));

        FactorySlots.Usage usage = count(KnownPartitions.UNKNOWN, workers);

        assertEquals(1, usage.capacity());
        assertEquals(RunTarget.BY_KEY, KnownPartitions.UNKNOWN.target(usage, RUN));
    }

    private static Worker on(String host, String id, int slots, int partition) {
        return new Worker(id, slots, SlotCountTest.NOW.minusSeconds(1), false, List.of(partition), List.of(), host);
    }

    /** Its key could give the command to the worker of the other host. */
    @Test
    void neverByKeyWhileAnotherHostTakesBuilds() {
        FactorySlots.Usage both = count(THREE, List.of(on("test:TEST-a", "TEST-1", 1, 0), on("test:TEST-b", "TEST-2", 1, 1)));
        FactorySlots.Usage withoutPartition = count(THREE, List.of(on("test:TEST-a", "TEST-1", 1, 7), on("test:TEST-b", "TEST-2", 1, 1)));

        assertThrows(NoRoomOnItsHost.class, () -> KnownPartitions.UNKNOWN.target(both, SlotNeeds.of("test:TEST-a"), RUN));
        assertThrows(NoRoomOnItsHost.class, () -> THREE.target(withoutPartition, SlotNeeds.of("test:TEST-a"), RUN));
        assertEquals(new RunTarget("TEST-1", 0), THREE.target(both, SlotNeeds.of("test:TEST-a"), RUN));
        assertEquals(RunTarget.BY_KEY, KnownPartitions.UNKNOWN.target(both, SlotNeeds.ANY, RUN));
    }

    @Test
    void byKeyWithOneHost() {
        FactorySlots.Usage usage = count(THREE, List.of(on("test:TEST-a", "TEST-1", 1, 0), on("test:TEST-a", "TEST-2", 1, 1)));

        assertEquals(RunTarget.BY_KEY, KnownPartitions.UNKNOWN.target(usage, SlotNeeds.of("test:TEST-a"), RUN));
    }

    /** A run worker with 0 slots reads no builds, so the key cannot give it one. */
    @Test
    void byKeyWhenTheOtherWorkerTakesNoBuilds() {
        FactorySlots.Usage usage = count(THREE, List.of(on("test:TEST-a", "TEST-1", 1, 0), on("test:TEST-b", "TEST-2", 0, 1)));

        assertEquals(RunTarget.BY_KEY, KnownPartitions.UNKNOWN.target(usage, SlotNeeds.of("test:TEST-a"), RUN));
    }

    /** B got the partition after the command for A was sent to it. */
    @Test
    void aCommandOnItsWayCountsForTheWorkerThatReadsItsPartitionNow() {
        FactorySlots.Usage usage = count(THREE, List.of(worker("TEST-a", 1, List.of(0)), worker("TEST-b", 1, List.of(1))), open(RUN, 1));

        assertEquals(0, load(usage, "TEST-a").sent());
        assertEquals(1, load(usage, "TEST-b").sent());
        assertEquals("TEST-a", THREE.target(usage, "TEST-next").workerId());
    }
}
