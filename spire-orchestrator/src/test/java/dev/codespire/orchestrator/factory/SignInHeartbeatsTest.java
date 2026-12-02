package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.HarnessSignInResult;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A sign-in's progress, and the end of one whose run worker went quiet (M5 sign-in progress, §3b–§3f, §5b).
 *
 * <p>Every time is fixed by the test: the heartbeat is moved into the past on the database's own clock, and the
 * process start the rule counts from is passed in, so nothing depends on how long ago this JVM started.
 */
@QuarkusTest
class SignInHeartbeatsTest {

    @Inject HarnessSignIns signIns;
    @Inject SignInHeartbeats heartbeats;
    @Inject SignInSweeps sweeps;
    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;
    @ConfigProperty(name = "kafka.bootstrap.servers") String bootstrap;

    private static final String OWNED = "TEST-beat-%";

    /** A process that started long before any of these rows: the start-time floor does not apply. */
    private static final Instant LONG_RUNNING = Instant.parse("1970-01-01T00:00:00Z");

    /** Well past {@link SignInHeartbeats#LOST_AFTER}. */
    private static final Duration SILENT = SignInHeartbeats.LOST_AFTER.plusSeconds(30);

    @AfterEach
    void clean() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM harness_sign_in WHERE label LIKE '" + OWNED + "'");
        }
    }

    private UUID start(String label) {
        HarnessSignIns.Started started = signIns.start(label, "codex", "TEST-operator");
        assertNull(started.refusal(), started.refusal());
        return started.view().id();
    }

    private void report(UUID id, String step) {
        signIns.progress(new HarnessSignInResult.Progress(id.toString(), step, Instant.EPOCH));
    }

    /** Moves the last heartbeat into the past, as if the owner had been quiet that long. */
    private void quietFor(UUID id, Duration quiet) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE harness_sign_in SET heartbeat_at = now() - make_interval(secs => ?) WHERE id=?")) {
            ps.setDouble(1, quiet.toSeconds()); ps.setObject(2, id); ps.executeUpdate();
        }
    }

    private HarnessSignIns.View view(UUID id) {
        return signIns.get(id).orElseThrow();
    }

    @Test
    void silentOwnerIsWorkerLost() throws Exception {
        UUID id = start("TEST-beat-silent");
        report(id, HarnessSignInResult.Progress.SEAL_RUNNING);
        quietFor(id, SILENT);

        sweeps.endLost(heartbeats.quiet(LONG_RUNNING), LONG_RUNNING);

        assertEquals("FAILED", view(id).state());
        assertEquals(HarnessSignInResult.Failed.WORKER_LOST, view(id).reason());
        List<JsonNode> cancels = cancelsFor(id);
        assertEquals(1, cancels.size(), "the workers are told to drop the unit");
        assertEquals(HarnessSignInResult.Failed.WORKER_LOST, cancels.get(0).path("reason").asText());
    }

    /** §3b: a restarted orchestrator has not read the beats sent while it was down; it must not call them missing. */
    @Test
    void restartedOrchestratorDoesNotFailAFreshSignIn() throws Exception {
        UUID id = start("TEST-beat-restart");
        report(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        quietFor(id, SILENT);
        Instant justStarted = Instant.now().minusSeconds(10);

        sweeps.endLost(heartbeats.quiet(justStarted), justStarted);

        assertEquals("PENDING", view(id).state());
        assertFalse(heartbeats.markLost(id, justStarted), "the write holds the same floor as the read");
        assertTrue(cancelsFor(id).isEmpty());
    }

    /**
     * §3b through the scheduled pass: the sweep itself must count from this process's start. The test above passes
     * its own floor, so only this one fails if the pass stops using {@link SignInHeartbeats#processStartedAt()}.
     */
    @Test
    void theScheduledSweepCountsFromProcessStart() throws Exception {
        // Installed first, so a scheduled pass that runs meanwhile uses the same floor as the one called here.
        QuarkusMock.installMockForType(new JustStartedHeartbeats(dataSource), SignInHeartbeats.class);
        UUID id = start("TEST-beat-restart-sweep");
        report(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        quietFor(id, Duration.ofSeconds(120));

        signIns.resendUnclaimed();

        assertEquals("PENDING", view(id).state());
        assertTrue(cancelsFor(id).isEmpty());
    }

    /** The floor the sweep uses is the JVM's own start, not this bean's creation or the first sweep. */
    @Test
    void processStartIsTheJvmStart() {
        assertEquals(Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()),
                heartbeats.processStartedAt());
    }

    /**
     * A process that started ten seconds ago. Only the start time is faked: the reads and writes are the real ones,
     * on the real database, because they are what the sweep's floor is applied to.
     */
    private static final class JustStartedHeartbeats extends SignInHeartbeats {
        private final Instant startedAt = Instant.now().minusSeconds(10);

        JustStartedHeartbeats(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Override Instant processStartedAt() { return startedAt; }
    }

    /** §5b: an older worker sends no progress, so a prompt alone must keep today's rules. */
    @Test
    void promptedWithoutHeartbeatIsNeverWorkerLost() throws Exception {
        UUID id = start("TEST-beat-old-worker");
        signIns.prompted(new HarnessSignInResult.Prompted(id.toString(), "https://auth.example.test/device",
                "TEST-CODE", Instant.now().plus(Duration.ofMinutes(10))));

        sweeps.endLost(heartbeats.quiet(LONG_RUNNING), LONG_RUNNING);

        assertEquals("PROMPTED", view(id).state());
        assertNull(view(id).heartbeatAt());
        assertFalse(heartbeats.markLost(id, LONG_RUNNING));
        assertTrue(cancelsFor(id).isEmpty());
    }

    /** §3c: the consumer is unordered, so an earlier step arriving late, or a repeat, moves nothing back. */
    @Test
    void lateProgressDoesNotMoveBack() {
        UUID id = start("TEST-beat-order");
        report(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        Instant reached = view(id).stepAt();
        Instant firstBeat = view(id).heartbeatAt();

        report(id, HarnessSignInResult.Progress.SEAL_PASSED);
        report(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        report(id, "TEST-STEP-FROM-A-NEWER-WORKER");

        HarnessSignIns.View after = view(id);
        assertEquals(HarnessSignInResult.Progress.WAITING_FOR_CODE, after.step());
        assertEquals(reached, after.stepAt(), "the step's time changes only when the step does");
        assertFalse(after.heartbeatAt().isBefore(firstBeat), "every report is still a beat");

        report(id, HarnessSignInResult.Progress.COLLECTING);
        assertEquals(HarnessSignInResult.Progress.COLLECTING, view(id).step());
        assertNotNull(view(id).stepAt());
    }

    /** A late beat after the unit ended is expected, and must not touch a closed row. */
    @Test
    void progressAfterTerminalChangesNothing() {
        UUID id = start("TEST-beat-closed");
        signIns.failed(new HarnessSignInResult.Failed(id.toString(), HarnessSignInResult.Failed.UNIT_FAILED,
                "TEST: closed before the beat"));

        report(id, HarnessSignInResult.Progress.SEAL_RUNNING);

        HarnessSignIns.View closed = view(id);
        assertEquals("FAILED", closed.state());
        assertNull(closed.step());
        assertNull(closed.stepAt());
        assertNull(closed.heartbeatAt());
    }

    /** §3d: a beat that lands after the quiet rows were read keeps the sign-in, and sends no Cancel. */
    @Test
    void heartbeatBetweenReadAndWriteWins() throws Exception {
        UUID id = start("TEST-beat-race");
        report(id, HarnessSignInResult.Progress.SEAL_RUNNING);
        quietFor(id, SILENT);
        List<UUID> read = heartbeats.quiet(LONG_RUNNING);
        assertTrue(read.contains(id), "quiet when the sweep read it");

        report(id, HarnessSignInResult.Progress.SEAL_RUNNING);
        sweeps.endLost(read, LONG_RUNNING);

        assertEquals("PENDING", view(id).state());
        assertTrue(cancelsFor(id).isEmpty());
    }

    @Test
    void cancelSentOnlyForRowsMarkedLost() throws Exception {
        UUID lost = openRowOfAnotherHarness("TEST-beat-lost");
        quietFor(lost, SILENT);
        UUID kept = start("TEST-beat-kept");
        report(kept, HarnessSignInResult.Progress.SEAL_RUNNING);

        sweeps.endLost(List.of(lost, kept), LONG_RUNNING);

        // The lost row's own Cancel is not read here: it has no Start to anchor the read on, and
        // silentOwnerIsWorkerLost proves a closed row gets its Cancel.
        assertEquals(HarnessSignInResult.Failed.WORKER_LOST, view(lost).reason());
        assertEquals("PENDING", view(kept).state());
        assertTrue(cancelsFor(kept).isEmpty(), "a row this pass did not close keeps its unit");
    }

    /**
     * A second open row. One harness holds one open sign-in at a time (V78), so it is written straight to the
     * table under a harness name of its own; only its state and heartbeat matter here.
     */
    private UUID openRowOfAnotherHarness(String label) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_sign_in (id, label, harness, state, started_by, created_at, heartbeat_at)
                VALUES (?, ?, 'TEST-harness', 'PENDING', 'TEST-operator', now(), now())
                """)) {
            ps.setObject(1, id); ps.setString(2, label); ps.executeUpdate();
        }
        return id;
    }

    /**
     * Every Cancel sent for this sign-in. Read until its Start has been seen: the Start went first on the same key,
     * so the same partition, and a Cancel sent before this call is behind it.
     */
    private List<JsonNode> cancelsFor(UUID id) throws Exception {
        List<JsonNode> own = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ConsumerConfig.GROUP_ID_CONFIG, "TEST-sign-in-beats-" + UUID.randomUUID(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"))) {
            consumer.subscribe(List.of("cs.harness-sign-in-commands"));
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (System.nanoTime() < deadline && own.stream().noneMatch(SignInHeartbeatsTest::isStart)) {
                collect(consumer, id, own);
            }
            assertTrue(own.stream().anyMatch(SignInHeartbeatsTest::isStart), "the sign-in's Start was read");
            collect(consumer, id, own);
        }
        return own.stream().filter(value -> "Cancel".equals(value.path("type").asText())).toList();
    }

    private static boolean isStart(JsonNode value) {
        return "Start".equals(value.path("type").asText());
    }

    private void collect(KafkaConsumer<String, String> consumer, UUID id, List<JsonNode> own) throws Exception {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
            if (id.toString().equals(record.key())) own.add(mapper.readTree(record.value()));
        }
    }
}
