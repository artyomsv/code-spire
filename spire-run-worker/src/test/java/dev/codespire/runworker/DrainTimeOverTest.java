package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A stop before the drain has ended: it is a stop like any other, and the log names the runs that it cuts. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(DrainTimeOverTest.Worker.class)
class DrainTimeOverTest extends DrainCase {

    /** Of its own: the stopped application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Override
    void beforeTheStop(List<RunCommand> factory) throws Exception {
        asksForADrain();
        assertStillDraining();

        String logged = LoggedText.of(WorkInHand.class, () -> hand.logLeft(null));

        for (RunCommand command : factory) {
            assertTrue(logged.contains(command.runId()), logged);
        }
    }

    @Test
    void theBuildIsLeftToTheNextWorker() throws Exception {
        aStopLeavesAsTheyAre(commands.command());
    }
}
