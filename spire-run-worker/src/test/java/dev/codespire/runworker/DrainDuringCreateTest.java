package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** A drain while the unit of a {@code /fix} is made: the registry does not know the run yet, and the drain waits for it. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(DrainDuringCreateTest.Worker.class)
class DrainDuringCreateTest extends DrainCase {

    /** Of its own: a drained application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Test
    void aRunWhoseUnitIsNotThereYetHoldsTheDrainOpen() throws Exception {
        RunCommand.ExecuteRun fix = fix();
        CountDownLatch creating = new CountDownLatch(1);
        CountDownLatch created = new CountDownLatch(1);
        arm.duringCreate = () -> {
            creating.countDown();
            HeldBuildFixture.await(created);
        };
        send(BUILD_LANE, fix);
        HeldBuildFixture.await(creating);

        try {
            asksForADrain();
            assertEquals(0, registry.size(), "guards the guard: a drain that asked the registry would end here");
            assertStillDraining();
        } finally {
            created.countDown();
        }

        await(() -> arm.working.contains(fix.runId()));
        assertStillDraining();
        arm.end(fix.runId());
        waitUntilDrained();
        assertEquals(List.of("RunFinished"), resultsOf(fix).stream().map(result -> result.get("type").asText()).toList());
    }
}
