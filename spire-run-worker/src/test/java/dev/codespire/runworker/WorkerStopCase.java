package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.command.RunCommand;
import io.smallrye.reactive.messaging.providers.connectors.WorkerPoolRegistry;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * A worker that stops while factory runs work (artyomsv/code-spire#668): the stop is on time, it interrupts them, and
 * it leaves every row, unit and topic as a killed process would. Only the row of a check says one thing more: its owner
 * gave it up, so the next worker ends it at once (artyomsv/code-spire#677). A review beside them is still reported.
 *
 * <p>One test for each class, because the library's pools take no more work after it. The stop is made of the two calls
 * that the application's own end makes, in the same order.
 */
abstract class WorkerStopCase extends BuildSlotsCase {

    /** The pools' 5 s and their two intervals, and room for a busy test host: far below the library's own 60 s. */
    static final Duration ON_TIME = Duration.ofSeconds(20);

    @Inject
    ReadOnlyRunShutdown shutdown;

    @Inject
    WorkerPoolRegistry pools;

    /** The runs that a stop left are still in the registry, so there is nothing to wait for but the threads. */
    @Override
    void endEverything() throws Exception {
        arm.working.forEach(arm::end);
        await(arm.working::isEmpty);
    }

    void aStopLeavesAsTheyAre(RunCommand... work) throws Exception {
        List<RunCommand> factory = List.of(work);
        RunCommand.ExecuteReviewRun review = review();
        for (RunCommand command : factory) {
            send(BUILD_LANE, command);
        }
        send(REVIEW_LANE, review);
        await(() -> arm.started.size() == factory.size() + 1);
        List<String> before = rowsOf(factory);
        beforeTheStop(factory);

        long begun = System.nanoTime();
        stops();
        Duration took = Duration.ofNanos(System.nanoTime() - begun);

        assertTrue(took.compareTo(ON_TIME) < 0, "the stop took " + took);
        waitForTheThreadsOf(factory);
        assertEquals(new HashSet<>(factory.stream().map(BuildSlotsCase::nameOf).toList()), Set.copyOf(arm.interrupted));
        List<String> touched = arm.touched.stream().filter(call -> !call.endsWith(review.runId())).toList();
        assertEquals(List.of(), touched, "the stop touched a factory run's unit");
        assertEquals(before, rowsOf(factory), "the stop changed a row of a factory run");
        assertEveryCheckIsGivenUp(factory);
        assertNothingIsReportedOf(factory);
        assertTheReviewIsReported(review);
    }

    /** The rows were read already, so whatever happens here must not change one either. */
    void beforeTheStop(List<RunCommand> factory) throws Exception {
        // Most stops come without a warning.
    }

    void stops() {
        shutdown.stop(null);
        pools.terminate(new Object());
    }

    /** A thread that went on after its interrupt has done all it would do once it has ended. */
    private void waitForTheThreadsOf(List<RunCommand> factory) throws InterruptedException {
        for (RunCommand command : factory) {
            Thread thread = arm.threads.get(nameOf(command));
            assertTrue(thread.join(ON_TIME), "a thread of " + command.runId() + " outlived the stop: " + thread);
        }
    }

    /** Written by the check's own thread, after its interrupt. */
    private void assertEveryCheckIsGivenUp(List<RunCommand> factory) throws SQLException {
        for (RunCommand command : factory) {
            if (command instanceof RunCommand.VerifyWork check) {
                assertTrue(isGivenUp(check), "the next worker would wait until this one counts as dead");
            }
        }
    }

    private boolean isGivenUp(RunCommand.VerifyWork check) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM runworker.work_verify
                WHERE attempt_id=? AND state='running' AND owner_id IS NULL AND owner_seen_at='-infinity'
                """)) {
            ps.setObject(1, check.attemptId());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /**
     * Each row in full: the lease's heartbeat and the build's state are columns like any other. Only the owner of a check
     * is left out, which {@link #assertEveryCheckIsGivenUp} looks at.
     */
    private List<String> rowsOf(List<RunCommand> factory) throws SQLException {
        List<String> rows = new ArrayList<>();
        for (RunCommand command : factory) {
            for (String table : HeldBuildCase.TABLES) {
                rows.addAll(rowsOf(table, command.runId()));
            }
        }
        assertFalse(rows.isEmpty(), "guards the guard: a claimed run has rows");
        return rows;
    }

    private List<String> rowsOf(String table, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT (" + ("work_verify".equals(table) ? "to_jsonb(t) - 'owner_id' - 'owner_seen_at'" : "t")
                        + ")::text FROM runworker." + table + " t WHERE run_id=? ORDER BY 1")) {
            ps.setString(1, runId);
            List<String> rows = new ArrayList<>();
            try (ResultSet row = ps.executeQuery()) {
                while (row.next()) {
                    rows.add(table + " " + row.getString(1));
                }
            }
            return rows;
        }
    }

    private void assertNothingIsReportedOf(List<RunCommand> factory) throws Exception {
        for (RunCommand command : factory) {
            assertEquals(List.of(), resultsOf(command), "a result of " + command.runId());
            assertEquals(List.of(), sent("cs.run-verifications", command.runId()));
        }
    }

    private void assertTheReviewIsReported(RunCommand.ExecuteReviewRun review) throws Exception {
        List<JsonNode> ended = resultsOf(review);

        assertEquals(1, ended.size(), ended.toString());
        assertEquals(ReadOnlyRunShutdown.DETAIL, ended.getFirst().get("detail").asText());
    }

    /** How the run ended, as the broker has it now. */
    List<JsonNode> resultsOf(RunCommand command) {
        return sent("cs.run-results", command.runId()).stream()
                .filter(result -> !"RunStarted".equals(result.get("type").asText())).toList();
    }

    /** All that the topic holds of one key now: a run, or a worker. */
    List<JsonNode> sent(String topic, String runId) {
        List<JsonNode> sent = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(partition -> new TopicPartition(topic, partition.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (runId.equals(record.key())) {
                        sent.add(read(record.value()));
                    }
                }
            }
        }
        return sent;
    }

    private JsonNode read(String value) {
        try {
            return mapper.readTree(value);
        } catch (JsonProcessingException notJson) {
            throw new IllegalStateException("a record on the topic is no JSON", notJson);
        }
    }
}
