package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;

/**
 * What the messaging library and a real broker do when {@link RunChannels} leaves a group (artyomsv/code-spire#678).
 * The library has no public call for it, so each statement that a drain relies on has a test here.
 */
@QuarkusTest
@TestProfile(LeaveGroupCase.OfItsOwn.class)
class LeaveGroupTest extends LeaveGroupCase {

    private static final Duration MAX_AGE = Duration.ofSeconds(3);

    @jakarta.inject.Inject
    io.smallrye.reactive.messaging.kafka.KafkaClientService clients;

    @Test
    void refreshingTheNextFetchPreservesTheUnacknowledgedPrefix() throws Exception {
        Lane lane = new Lane(5, LONG);
        send(lane, "acked", "pending");
        BuildSlotsCase.await(() -> lane.taken.size() == 2);
        lane.ack(0);
        var reader = clients.getConsumer(lane.name);
        // Hold the connector between polls while the queue grows. Use a virtual clock for the delay.
        reader.runOnPollingThread(client -> {
            var recovery = new dev.codespire.kafka.FetchRecovery();
            var group = client.groupMetadata();
            send(lane, "queued");
            assertEquals(0, recovery.sample(client, 0, () -> channels.hasLeft(lane.name)));
            assertEquals(1, recovery.sample(client, Duration.ofSeconds(10).toNanos(),
                    () -> channels.hasLeft(lane.name)));
            assertEquals(group.groupId(), client.groupMetadata().groupId());
            assertEquals(group.generationId(), client.groupMetadata().generationId());
        }).await().atMost(WITHIN_SECONDS);
        send(lane, "fresh");
        BuildSlotsCase.await(() -> lane.taken.size() == 4);
        assertEquals(List.of("acked", "pending", "queued", "fresh"), lane.payloads());
        lane.ack(2);
        lane.ack(3);
        channels.leave(lane.name);
        try (var next = nextWorkerOf(lane)) {
            assertEquals(List.of("pending", "queued", "fresh"), read(next, 3));
        }
    }

    @Test
    void anotherMemberGetsTheNextRecordAfterThisOneLeft() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "first");
        BuildSlotsCase.await(() -> lane.taken.size() == 1);
        lane.ack(0);
        try (KafkaConsumer<String, String> next = nextWorkerOf(lane)) {
            BuildSlotsCase.await(() -> {
                next.poll(Duration.ofMillis(200));
                return next.groupMetadata().generationId() > 0;
            });
            assertEquals(Set.of(), next.assignment(), "guards the guard: both are members, and the lane has the partition");

            channels.leave(lane.name);
            send(lane, "second");

            assertTrue(read(next, 1).contains("second"), "nobody read a record that came after the lane had left");
        }
        assertTrue(lane.isAlive());
    }

    @Test
    void anUnackedRecordGoesToTheNextMemberAndAnAckedOneDoesNot() throws Exception {
        Lane lane = new Lane(2, LONG);
        send(lane, "acked", "unacked", "waiting for a slot");
        BuildSlotsCase.await(() -> lane.taken.size() == 2);
        lane.ack(0);

        channels.leave(lane.name);
        lane.freeOneSlot();

        try (KafkaConsumer<String, String> next = nextWorkerOf(lane)) {
            assertEquals(List.of("unacked", "waiting for a slot"), read(next, 2));
        }
        assertEquals(List.of("acked", "unacked"), lane.payloads(), "a slot that is free later gets nothing more");
        assertTrue(lane.isAlive(), "and asking for more does not fail the channel");
    }

    @Test
    void anUnackedRecordFailsNoChannelAfterTheClose() throws Exception {
        Lane left = new Lane(1, MAX_AGE);
        Lane stays = new Lane(1, MAX_AGE);
        send(stays, "in hand");
        BuildSlotsCase.await(() -> stays.taken.size() == 1);
        send(left, "in hand"); // Last: its age runs from here, and it must be left before the limit.
        BuildSlotsCase.await(() -> left.taken.size() == 1);
        channels.leave(left.name);

        BuildSlotsCase.await(() -> !stays.isAlive()); // Guards the guard: the age does fail a channel that stays.
        Thread.sleep(MAX_AGE.multipliedBy(2)); // Past the limit of the lane that left, and past a look at the ages.
        assertTrue(left.isAlive(), "a record that this worker gave back failed its channel");
    }

    @Test
    void theOtherChannelStillDelivers() throws Exception {
        Lane left = new Lane(1, LONG);
        Lane other = new Lane(2, LONG);
        send(left, "in hand");
        send(other, "in hand");
        BuildSlotsCase.await(() -> left.taken.size() == 1 && other.taken.size() == 1);

        channels.leave(left.name);
        send(other, "after it");

        BuildSlotsCase.await(() -> other.taken.size() == 2);
        assertTrue(other.isAlive());
    }

    /** The handler of a run acks after its claim, which may take longer than the close. */
    @Test
    void anAckAfterTheCloseCompletes() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "in hand");
        BuildSlotsCase.await(() -> lane.taken.size() == 1);

        channels.leave(lane.name);

        lane.ack(0);
        assertTrue(lane.isAlive());
    }

    /** The image's health check asks for readiness, so a worker that drains reads unhealthy. The guide says so. */
    @Test
    void readinessAfterTheCloseIsWhatTheGuideSays() throws Exception {
        Lane lane = new Lane(1, LONG);
        send(lane, "in hand");
        BuildSlotsCase.await(() -> lane.taken.size() == 1 && lane.isReady());

        channels.leave(lane.name);

        assertFalse(lane.isReady());
        assertTrue(lane.isAlive());
    }
}
