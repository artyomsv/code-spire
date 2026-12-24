package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import io.smallrye.health.SmallRyeHealthReporter;
import io.smallrye.reactive.messaging.providers.extension.HealthCenter;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

/**
 * What a liveness probe is told when the close of a channel looks like a failure to the library. The library's own two
 * records of it are made here, because the call that breaks is a matter of microseconds ({@link RunChannels}).
 *
 * <p>One test: neither a failure nor a leave can be taken back, so the application is of its own.
 */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(LivenessAfterALeaveTest.OfItsOwn.class)
class LivenessAfterALeaveTest {

    public static class OfItsOwn implements QuarkusTestProfile {
    }

    private static final IllegalStateException BROKEN = new IllegalStateException("TEST the consumer was closed");

    @Inject
    HealthCenter library;

    @Inject
    SmallRyeHealthReporter probe;

    @Inject
    RunChannels channels;

    @Test
    void aChannelThatWasLeftDoesNotRestartTheWorkerAndAnyOtherDoes() throws InterruptedException {
        BuildSlotsCase.await(this::isLive);
        library.report(RunAckBudget.WORK_CHANNEL, BROKEN);
        assertFalse(isLive(), "guards the guard: a channel that this worker did not leave counts");
        channels.leaveAll();
        assertTrue(isLive(), "the channel by its name");

        library.reportApplicationFailure(RunDispatcher.class.getName() + "#onCommand", BROKEN);
        assertTrue(isLive(), "the channel by the method that reads it");

        assertTrue(library.getReadiness().getChannels().stream()
                .anyMatch(channel -> RunAckBudget.WORK_CHANNEL.equals(channel.getChannel()) && !channel.isOk()),
                "only the liveness restarts a worker, so the readiness still tells of the failure");

        library.reportApplicationFailure(RunControlListener.class.getName() + "#onControl", BROKEN);
        assertFalse(isLive(), "a drain needs its control channel: a cancel and a permit come there");
    }

    private boolean isLive() {
        return !probe.getLiveness().isDown();
    }
}
