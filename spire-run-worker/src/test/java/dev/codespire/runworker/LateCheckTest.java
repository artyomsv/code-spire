package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.VerifyWait;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;
import org.junit.jupiter.api.Test;

/** A check that waited on the topic, for example while the last worker drained, until the orchestrator gave it up. */
class LateCheckTest extends VerifyWorkerCase {

    private static final Duration ROOM = Duration.ofMinutes(1);

    private final List<String> acked = new ArrayList<>();

    /** Of the time that the record says, which an older orchestrator sets as well. */
    private void deliver(Duration age) {
        deliver(age, command);
    }

    private void deliver(Duration age, RunCommand.VerifyWork command) {
        long sent = Instant.now().minus(age).toEpochMilli();
        ConsumerRecord<String, RunCommand> record = new ConsumerRecord<>("TEST-topic", 0, 0, sent, TimestampType.CREATE_TIME,
                0, 0, command.runId(), command, new RecordHeaders(), Optional.empty());
        Message<RunCommand> message = Message.of(command,
                Metadata.of(new IncomingKafkaRecordMetadata<>(record, RunAckBudget.WORK_CHANNEL)), () -> {
                    acked.add("acked");
                    return CompletableFuture.completedFuture(null);
                });
        worker.execute(message, command).toCompletableFuture().join();
    }

    private Duration waitedFor() {
        return Duration.ofSeconds(command.timeoutSeconds()).plus(VerifyWait.GRACE);
    }

    @Test void aCheckThatNobodyWaitsForIsNotBegun() {
        deliver(waitedFor().plus(ROOM));

        assertEquals(Set.of(), claimed);
        assertEquals(0, verifies);
        assertEquals(List.of("acked"), acked, "or the broker brings it again");
    }

    @Test void aCheckThatIsStillWaitedForRuns() {
        deliver(waitedFor().minus(ROOM));

        assertEquals(1, verifies);
    }

    /** The time of the record counts only without an end, and then with the limit for new workers. */
    @Test void aCheckWithToolsIsWaitedForAsLongAsItsRealLimitSays() {
        deliver(waitedFor().plus(ROOM), command.withImages(List.of(CheckImagesCase.JDK)).forImageMakers());

        assertEquals(Set.of(), claimed);
        assertEquals(List.of("acked"), acked);
    }

    /** Its images and its real limit were lost, so only a refusal is right, and somebody must hear of it. */
    @Test void aCheckWithNoRealLimitIsTakenAndNotDropped() {
        deliver(waitedFor().plus(ROOM), new RunCommand.VerifyWork(command.runId(), command.work(), command.attemptId(), command.head(),
                command.commands(), Long.MAX_VALUE));

        assertEquals(1, claimed.size());
        assertEquals(List.of("acked"), acked);
    }

    /** The send can wait for a silent broker, so the record is younger than the claim that the orchestrator counts from. */
    @Test void theEndInTheCommandCountsAndNotTheTimeOfTheRecord() {
        deliver(Duration.ZERO, command.endingAt(Instant.now().minusSeconds(1)));

        assertEquals(0, verifies, "the orchestrator has given it up");
    }

    @Test void aCheckBeforeItsEndRunsHoweverOldTheRecordIs() {
        deliver(waitedFor().plus(ROOM), command.endingAt(Instant.now().plus(ROOM)));

        assertEquals(1, verifies);
    }
}
