package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.orchestrator.factory.FactoryConfig;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.FactoryRunProjection.QueuedRun;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Which runs hold a slot and which workers give some, on the real tables. */
@QuarkusTest
class FactorySlotsTest {

    @Inject javax.sql.DataSource dataSource;
    @Inject FactorySlots slots;
    @Inject FactoryRunProjection runs;
    @Inject RunWorkerStatusConsumer statuses;
    @Inject FactoryConfig factory;

    private final List<String> made = new ArrayList<>();
    private int heldBefore;

    @BeforeEach
    void countWhatOtherTestsLeft() throws SQLException {
        execute("DELETE FROM run_worker");
        heldBefore = slots.usage().inUse();
    }

    @AfterEach
    void clean() throws SQLException {
        execute("DELETE FROM run_worker");
        for (String run : made) {
            execute("DELETE FROM factory_run WHERE run_id=?", run);
        }
    }

    private void execute(String sql, Object... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                ps.setObject(index + 1, values[index]);
            }
            ps.executeUpdate();
        }
    }

    private int held() {
        return slots.usage().inUse() - heldBefore;
    }

    private QueuedRun row() {
        String id = "run::github:TEST-WS/TEST-REPO:TEST-slot-" + UUID.randomUUID() + ":1";
        made.add(id);
        return new QueuedRun(id, "codex", "TEST-MODEL", "main", "a".repeat(40), "TEST-branch", "TEST-bot", null);
    }

    private String build() {
        QueuedRun row = row();
        assertTrue(runs.queued(row, null, null));
        return row.runId();
    }

    private long sent;

    private void worker(String id, int buildSlots) {
        worker(id, buildSlots, ++sent);
    }

    private void worker(String id, int buildSlots, long sequence) {
        statuses.keep(new RunWorkerStatus(id, "DOCKER", buildSlots, sequence, Instant.EPOCH));
    }

    @ParameterizedTest
    @CsvSource({"queued,1", "running,1", "dispatch_uncertain,1", "awaiting_delivery,0", "failed,0", "cancelled,0", "succeeded,0"})
    void onlyARunWithoutAnEndHoldsASlot(String status, int expected) throws SQLException {
        String run = build();
        boolean isEnded = List.of("failed", "cancelled", "succeeded").contains(status);

        execute("UPDATE factory_run SET status=?, ended_at=CASE WHEN ? THEN now() END, failure_cause=? WHERE run_id=?",
                status, isEnded, "failed".equals(status) ? "AGENT_FAILED" : null, run);

        assertEquals(expected, held());
    }

    @ParameterizedTest
    @EnumSource(ReviewRunBinding.Kind.class)
    void aReviewHoldsNoSlot(ReviewRunBinding.Kind kind) {
        assertTrue(runs.queued(row().asReviewFor(new ReviewRunBinding("review::TEST-WS/TEST-REPO#1", kind, 1,
                "a".repeat(40), "TEST-slot#" + kind, 1)), null, null));

        assertEquals(0, held());
    }

    @Test
    void aFixHoldsASlot() {
        assertTrue(runs.queued(row().asFixFor("review::TEST-WS/TEST-REPO#1", "TEST-thread", "TEST-comment-" + UUID.randomUUID()), null, null));
        assertEquals(1, held());
    }

    @Test
    void aRunWithoutNewsGivesItsSlotBackAfterTheLimit() throws SQLException {
        String run = build();
        execute("UPDATE factory_run SET started_at=now()-interval '89 minutes' WHERE run_id=?", run);
        assertEquals(1, held());
        execute("UPDATE factory_run SET started_at=now()-interval '91 minutes' WHERE run_id=?", run);
        assertEquals(0, held());

        execute("UPDATE factory_run SET agent_started_at=now()-interval '10 minutes' WHERE run_id=?", run);
        assertEquals(1, held(), "the limit counts from the agent's start: before it the run may have waited in Kafka");
    }

    @Test
    void theWorkersSeenLatelyAreAddedUpAndTheLastStatusOfEachCounts() throws SQLException {
        assertFalse(slots.usage().isGated(), "no worker ever reported");
        worker("TEST-one", 2);
        worker("TEST-two", 3);
        assertEquals(5, slots.usage().capacity());

        worker("TEST-two", 0);
        assertEquals(2, slots.usage().capacity(), "a stopping worker says 0");
        execute("UPDATE run_worker SET seen_at=now()-interval '91 seconds' WHERE worker_id='TEST-one'");
        assertTrue(slots.usage().isGated());
        assertTrue(slots.usage().hasNoWorker());
    }

    @Test
    void aWorkerNotSeenForADayIsForgottenByTheNextStatus() throws SQLException {
        worker("TEST-old", 2);
        worker("TEST-recent", 2);
        execute("UPDATE run_worker SET seen_at=now()-interval '25 hours' WHERE worker_id='TEST-old'");
        execute("UPDATE run_worker SET seen_at=now()-interval '23 hours' WHERE worker_id='TEST-recent'");

        worker("TEST-new", 1);

        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT string_agg(worker_id, ',' ORDER BY worker_id) FROM run_worker");
             java.sql.ResultSet rs = ps.executeQuery()) {
            rs.next();
            assertEquals("TEST-new,TEST-recent", rs.getString(1));
        }
    }

    /** A record can be read twice: after a crash before its offset was committed, or by another orchestrator. */
    @Test
    void aStatusThatIsNotNewerChangesNothing() throws SQLException {
        worker("TEST-one", 2, 7);
        execute("UPDATE run_worker SET seen_at=now()-interval '2 minutes'");
        worker("TEST-one", 2, 7);
        assertTrue(slots.usage().hasNoWorker(), "the same status again is no sign of life");

        worker("TEST-one", 0, 9);
        worker("TEST-one", 2, 8);
        assertTrue(slots.usage().hasNoWorker(), "a stopping worker said 0, and an older status does not take that back");

        worker("TEST-one", 2, 10);
        assertEquals(2, slots.usage().capacity());
    }

    /** With it the table would be empty, which means that no worker ever reported and that there is no limit. */
    @Test
    void anOldStatusReadAgainForgetsNobody() throws SQLException {
        worker("TEST-one", 2, 7);
        execute("UPDATE run_worker SET seen_at=now()-interval '25 hours'");

        worker("TEST-one", 2, 7);

        assertTrue(slots.usage().hasNoWorker());
    }

    @Test
    void moreSlotsThanAnIntHoldsAreCounted() {
        worker("TEST-one", Integer.MAX_VALUE);
        worker("TEST-two", 1);

        assertEquals(2_147_483_648L, slots.usage().capacity());
    }

    @Test
    void aBrokenStatusIsDroppedNotThrown() {
        statuses.keep(null);
        statuses.keep(new RunWorkerStatus("TEST-one", null, 2, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-one", " ", 2, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus(null, "DOCKER", 2, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("", "DOCKER", 0, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-one", "DOCKER", -1, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-one", "DOCKER", null, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-one", "DOCKER", 0, 0, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-one", "DOCKER", 0, -1, Instant.EPOCH));
        assertFalse(slots.usage().isGated());
        try (RunWorkerStatusDeserializer deserializer = new RunWorkerStatusDeserializer()) {
            assertNull(deserializer.deserialize("cs.run-worker-status", "not json".getBytes(StandardCharsets.UTF_8)));
            String withoutSlots = "{\"workerId\":\"TEST-one\",\"arm\":\"DOCKER\",\"sequence\":1}";
            statuses.keep(deserializer.deserialize("cs.run-worker-status", withoutSlots.getBytes(StandardCharsets.UTF_8)));
            assertFalse(slots.usage().isGated(), "a status without its slots is not a worker with none");
            String json = "{\"workerId\":\"TEST-one\",\"arm\":\"KUBERNETES\",\"buildSlots\":2,\"sequence\":3,\"at\":\"1970-01-01T00:00:00Z\"}";
            assertEquals(new RunWorkerStatus("TEST-one", "KUBERNETES", 2, 3, Instant.EPOCH),
                    deserializer.deserialize("cs.run-worker-status", json.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "-0.5, 1", "0.5, 1", "1.5, 1", "2.0, 1", "2e0, 1", "'\"2\"', 1", "'\"\"', 1", "true, 1", "false, 1", "null, 1",
        "4294967296, 1", "-4294967295, 1", "18446744073709551617, 1",
        "2, 1.5", "2, 1.0", "2, 1e0", "2, '\"1\"'", "2, '\"\"'", "2, true", "2, null",
        "2, 18446744073709551617", "2, -18446744073709551615"})
    void aNumberThatIsNotWrittenAsAWholeNumberIsDropped(String buildSlots, String sequence) {
        try (RunWorkerStatusDeserializer deserializer = new RunWorkerStatusDeserializer()) {
            RunWorkerStatus refused = deserializer.deserialize("cs.run-worker-status", status(buildSlots, sequence));
            assertNull(refused);
            statuses.keep(refused);
            assertFalse(slots.usage().isGated(), "the table must stay empty");

            statuses.keep(deserializer.deserialize("cs.run-worker-status", status("2", "1")));
            assertTrue(slots.usage().isGated(), "the next good status counts, with a field that is not known here");
        }
    }

    private static byte[] status(String buildSlots, String sequence) {
        String json = "{\"workerId\":\"TEST-one\",\"arm\":\"DOCKER\",\"buildSlots\":" + buildSlots + ",\"sequence\":" + sequence
                + ",\"at\":\"1970-01-01T00:00:00Z\",\"TEST-newer\":{\"TEST\":0.5}}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void aLimitThatIsNotWholeSecondsRefusesStartup() {
        FactorySlots wrong = new FactorySlots();
        wrong.factory = factory;
        for (Duration limit : List.of(Duration.ZERO, Duration.ofMinutes(-1), Duration.ofMillis(500), Duration.ofMillis(90_500))) {
            wrong.holdLimit = limit;
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> wrong.check(null));
            assertTrue(refused.getMessage().contains("SPIRE_FACTORY_SLOT_HOLD_LIMIT"));
        }
        wrong.holdLimit = Duration.ofMinutes(1);
        assertDoesNotThrow(() -> wrong.check(null), "a short limit is a warning only");
    }
}
