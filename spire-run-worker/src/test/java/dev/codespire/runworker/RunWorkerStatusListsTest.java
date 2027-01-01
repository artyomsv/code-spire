package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.ToolImages;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a worker says of the partitions that it reads and the work that it has. */
class RunWorkerStatusListsTest extends RunWorkerStatusReporterCase {

    /** Null would mark it as an older worker. */
    @Test
    void aStatusSaysWhatItReadsAndWhatItHas() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        assertEquals(List.of(1, 4), last().partitions(), "assigned before the start, and told after it");
        assertEquals(List.of(), last().holds());
        assertEquals(false, last().stopped());

        reporter.laneWork.enter(DraftDispatchTest.DRAFT);
        reporter.report();

        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds());
    }

    /** Null would mark it as a worker that cannot run a check with tools. */
    @Test
    void aStatusSaysHowItMakesTheImageOfACheck() {
        for (Map.Entry<String, ToolImages> arm : Map.of("docker", ToolImages.LOCAL, "kubernetes", ToolImages.REGISTRY_REQUIRED).entrySet()) {
            reporter(arm.getKey()).started(new StartupEvent());

            assertEquals(arm.getValue(), last().toolImages());
        }
    }

    @Test
    void aDrainingWorkerReadsNothingAndKeepsWhatItHas() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        reporter.laneWork.enter(DraftDispatchTest.DRAFT);

        reporter.hand.drain();
        reporter.report();

        assertEquals(0, last().buildSlots());
        assertEquals(List.of(), last().partitions());
        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds());
        assertEquals(false, last().stopped(), "it finishes what it has");
    }

    @Test
    void aStoppingWorkerSaysSoWithWhatItLeaves() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        reporter.laneWork.enter(DraftDispatchTest.DRAFT);

        reporter.stopping(new ShutdownEvent());
        reporter.laneWork.leave(DraftDispatchTest.DRAFT);
        reporter.report();

        assertEquals(true, last().stopped());
        assertEquals(List.of(), last().partitions());
        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds(), "its pods are still there");
    }

    @Test
    void theFirstStatusWaitsForAPartition() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        reporter.started(new StartupEvent());
        assertEquals(0, sent.size(), "several workers that start at once would all say that they read none");

        assign(reporter);
        assertEquals(0, sent.size(), "the broker gave it nothing yet");
        assign(reporter, 7);

        assertEquals(List.of(7), last().partitions());
    }

    @Test
    void aWorkerThatGetsNoPartitionIsHeardAtTheFirstTickAfter55Seconds() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        now = -Duration.ofSeconds(10).toNanos();
        reporter.started(new StartupEvent());
        now += Duration.ofSeconds(54).toNanos();
        reporter.report();
        assertEquals(0, sent.size());

        now += Duration.ofSeconds(1).toNanos();
        reporter.report();

        assertEquals(List.of(), last().partitions());
        assertEquals(3, last().buildSlots());
    }

    @Test
    void aWorkerWithItsLaneOffWaitsForNoPartition() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        reporter.buildLane.setting = "off";

        reporter.started(new StartupEvent());

        assertEquals(0, last().buildSlots());
        assertEquals(List.of(), last().partitions());
    }
}
