package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link LeaveGroupTest} for a topic of several partitions, as the chart gives the topics of the runs (artyomsv/code-spire#679). */
@QuarkusTest
@TestProfile(LeaveGroupCase.OfItsOwn.class)
class LeaveGroupPartitionsTest extends LeaveGroupCase {

    private static final int ROUNDS = 20;

    @Test
    void aLeaveGivesEveryPartitionAway() throws Exception {
        Lane lane = new Lane(12, LONG, 12);
        send(lane, IntStream.range(0, 12).mapToObj(String::valueOf).toArray(String[]::new));
        BuildSlotsCase.await(() -> lane.taken.size() == 12);
        Object acked = lane.payloads().getFirst();
        lane.ack(0);

        channels.leave(lane.name);

        try (KafkaConsumer<String, String> next = nextWorkerOf(lane)) {
            List<String> read = read(next, 11);
            assertEquals(11, read.size(), "every record that was not acked, once: " + read);
            assertEquals(11, Set.copyOf(read).size(), "every record that was not acked, once: " + read);
            assertFalse(read.contains(acked), "an acked one came again: " + read);
        }
        assertTrue(lane.isAlive());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void leavingWhileRecordsArriveKeepsLivenessUp(int partitions) throws Exception {
        String[] many = new String[500];
        Arrays.fill(many, "one of many");
        List<Lane> lanes = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            Lane lane = new Lane(many.length, LONG, partitions);
            lanes.add(lane);
            send(lane, many);
            BuildSlotsCase.await(() -> !lane.taken.isEmpty());

            channels.leave(lane.name);
        }

        assertEquals(List.of(), lanes.stream().filter(lane -> !lane.isAlive()).map(lane -> lane.name).toList());
        assertTrue(lanes.stream().anyMatch(lane -> lane.taken.size() < many.length),
                "guards the guard: at least one lane was left while it read");
    }
}
