package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

/**
 * Permits that wait hold no thread of the pool that cancels run on (artyomsv/code-spire#679). The records come through the
 * real channel, because a call of the listener would bring its own thread.
 */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(PermitsOnTheControlChannelTest.SmallPool.class)
class PermitsOnTheControlChannelTest extends BuildSlotsCase {

    private static final int THREADS = 8;

    private static final int PERMITS = THREADS + 1;

    /** The channel's threads are the application's default pool. */
    public static class SmallPool extends OneSlot {
        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> overrides = super.getConfigOverrides();
            overrides.put("quarkus.thread-pool.max-threads", String.valueOf(THREADS));
            return overrides;
        }
    }

    @Inject
    WorkRunWorker worker;

    @Inject
    WorkInHand hand;

    @Inject
    RunClaimStore claims;

    private final AtomicInteger waiting = new AtomicInteger();

    private final CountDownLatch isBack = new CountDownLatch(1);

    /** Each permit finds no arm, and then waits for its next try until the test ends the fault. */
    private void theArmIsAway() {
        arm.duringTheList = () -> {
            if (isBack.getCount() > 0) {
                throw new IllegalStateException("TEST daemon away");
            }
        };
        ClientProxy.unwrap(worker).handBacks.pause = wait -> {
            waiting.incrementAndGet();
            isBack.await(60, TimeUnit.SECONDS);
        };
    }

    @Test
    void aCancelIsDoneWhileMorePermitsWaitThanThePoolHasThreads() throws Exception {
        List<RunCommand> permits = new ArrayList<>();
        for (int i = 0; i < PERMITS; i++) {
            RunCommand.ExecuteWorkRun build = waitingBuild();
            runs.acknowledged(HeldBuildFixture.ready(build)); // Long ago, or nobody would have given a permit for it.
            permits.add(HeldBuildFixture.permitOf(build));
        }
        RunCommand.ExecuteWorkRun unwanted = waitingBuild();
        theArmIsAway();

        try {
            for (RunCommand permit : permits) {
                send(CONTROL_LANE, permit);
            }
            await(() -> waiting.get() == PERMITS);
            send(CONTROL_LANE, new RunCommand.CancelRun(unwanted.runId(), "TEST cancellation"));
            await(() -> claims.taken(unwanted.runId(), RunDispatcher.CANCEL_SLOT));
            assertEquals(PERMITS, hand.names().size(), "each permit still waits: " + hand.names());
        } finally {
            isBack.countDown();
        }

        await(hand::isEmpty);
        await(() -> committed() == PERMITS + 1);
    }

    /** How many records of the control topic the worker has done with, as the broker knows it. */
    private static long committed() {
        String group = ConfigProvider.getConfig().getValue("mp.messaging.incoming." + CONTROL_LANE + ".group.id", String.class);
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", brokers()))) {
            return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get(30, TimeUnit.SECONDS)
                    .values().stream().mapToLong(OffsetAndMetadata::offset).sum();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the offsets of " + group + " were read", interrupted);
        } catch (ExecutionException | TimeoutException unread) {
            throw new IllegalStateException("the offsets of " + group + " could not be read", unread);
        }
    }
}
