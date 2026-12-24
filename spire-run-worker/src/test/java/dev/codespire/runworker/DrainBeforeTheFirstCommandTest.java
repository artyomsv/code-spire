package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A group that never saved a place, as on a new installation: what comes in the drain is still read by the next worker. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(DrainBeforeTheFirstCommandTest.Worker.class)
class DrainBeforeTheFirstCommandTest extends DrainCase {

    /** Of its own: a drained application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Test
    void theFirstBuildOfAllIsReadByTheNextWorker() throws Exception {
        asksForADrain();
        waitUntilDrained();
        RunCommand.ExecuteRun fix = fix();

        send(BUILD_LANE, fix);

        assertEquals(List.of(fix.runId()), theNextWorkerReads(BUILD_LANE, 1));
        assertEquals(List.of(), arm.started);
    }
}
