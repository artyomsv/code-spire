package dev.codespire.runworker;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import org.junit.jupiter.api.Test;

/** A stop with two slots: a build and a check. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(StopDuringBuildAndCheckTest.Worker.class)
class StopDuringBuildAndCheckTest extends WorkerStopCase {

    /** Of its own: the stopped application serves no other test. */
    public static class Worker extends TwoSlots {
    }

    @Test
    void bothAreLeftToTheNextWorker() throws Exception {
        aStopLeavesAsTheyAre(commands.command(), check());
    }
}
