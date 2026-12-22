package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import jakarta.inject.Inject;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** A stop while the unit of a finished {@code /fix} is removed: the next worker finds no unit, so this one must say it. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(StopDuringRemovalTest.Worker.class)
class StopDuringRemovalTest extends WorkerStopCase {

    /** Of its own: the stopped application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Inject
    WorkspaceLeases leases;

    @Test
    void theFinishedFixIsReportedBeforeTheWorkerEnds() throws Exception {
        RunCommand.ExecuteRun fix = fix();
        CountDownLatch removing = new CountDownLatch(1);
        CountDownLatch removed = new CountDownLatch(1);
        arm.duringDestroy = () -> {
            removing.countDown();
            HeldBuildFixture.await(removed);
        };
        send(BUILD_LANE, fix);
        await(() -> arm.started.contains(fix.runId()));
        arm.end(fix.runId());
        HeldBuildFixture.await(removing);

        Thread stop = Thread.ofPlatform().start(this::stops);
        await(registry::isStopping);
        removed.countDown();

        assertTrue(stop.join(ON_TIME), "the stop did not end");
        assertEquals(List.of("RunFinished"), resultsOf(fix).stream().map(result -> result.get("type").asText()).toList());
        assertTrue(leases.find(fix.runId()).isEmpty(), "nothing is left for the next worker to find");
    }
}
