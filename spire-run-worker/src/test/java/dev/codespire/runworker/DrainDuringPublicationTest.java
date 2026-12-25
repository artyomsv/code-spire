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

/** A permit that comes in a drain is used here, because there may be no other worker, and the drain waits for its end. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(DrainDuringPublicationTest.Worker.class)
class DrainDuringPublicationTest extends DrainCase {

    /** Of its own: a drained application serves no other test. */
    public static class Worker extends OneSlot {
    }

    @Test
    void thePublicationIsMadeAndReportedBeforeTheDrainEnds() throws Exception {
        RunCommand.ExecuteWorkRun waiting = waitingBuild();
        runs.acknowledged(HeldBuildFixture.ready(waiting)); // Long ago, or nobody would have given a permit for it.
        RunCommand.ExecuteRun fix = fix(); // Keeps the drain open until the permit is there.
        CountDownLatch publishing = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        arm.duringPublication = () -> {
            publishing.countDown();
            HeldBuildFixture.await(published);
        };
        send(BUILD_LANE, fix);
        await(() -> arm.working.contains(fix.runId()));

        try {
            asksForADrain();
            send(CONTROL_LANE, HeldBuildFixture.permitOf(waiting));
            HeldBuildFixture.await(publishing);
            arm.end(fix.runId());
            await(() -> hand.names().equals(List.of(waiting.runId())));
            assertStillDraining();
        } finally {
            published.countDown();
        }

        waitUntilDrained();
        assertEquals(List.of("RunFinished"),
                resultsOf(waiting).stream().map(result -> result.get("type").asText()).toList());
    }
}
