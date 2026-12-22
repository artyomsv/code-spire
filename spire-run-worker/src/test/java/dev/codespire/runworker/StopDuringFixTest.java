package dev.codespire.runworker;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import org.junit.jupiter.api.Test;

/** A stop with one slot, which a {@code /fix} holds. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(StopDuringFixTest.Worker.class)
class StopDuringFixTest extends WorkerStopCase {

    /** Of its own: the stopped application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Test
    void theFixIsLeftToTheNextWorker() throws Exception {
        aStopLeavesAsTheyAre(fix());
    }
}
