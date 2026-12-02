package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The Cancel for a lost sign-in is sent until the broker takes it, and only while a unit could still be left. The
 * sweep runs on the real database with a broker that this test can take down.
 */
@QuarkusTest
class SignInSweepsTest {

    @Inject DataSource dataSource;
    @Inject SignInHeartbeats heartbeats;

    private static final String OWNED = "TEST-sweep-%";

    /** A process that started long before any of these rows: the start-time floor does not apply. */
    private static final Instant LONG_RUNNING = Instant.parse("1970-01-01T00:00:00Z");

    private final FakeCommands commands = new FakeCommands();

    private final SignInSweeps sweeps = new SignInSweeps();

    @BeforeEach
    void wire() {
        sweeps.dataSource = dataSource;
        sweeps.heartbeats = heartbeats;
        sweeps.commands = commands;
    }

    @AfterEach
    void clean() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM harness_sign_in WHERE label LIKE '" + OWNED + "'");
        }
    }

    @Test
    void aFailedCancelIsSentAgainOnTheNextPassAndStopsOnceSent() throws SQLException {
        UUID id = quietRow("TEST-sweep-retried");
        commands.down = true;

        sweeps.endLost(List.of(id), LONG_RUNNING);

        assertEquals(HarnessSignInResult.Failed.WORKER_LOST, reason(id));
        assertNull(cancelSentAt(id), "a Cancel the broker did not take is still owed");
        commands.down = false;

        sweeps.resendLostCancels();

        assertEquals(List.of(new HarnessSignInCommand.Cancel(id.toString(), HarnessSignInResult.Failed.WORKER_LOST)),
                cancelsFor(id));
        assertNotNull(cancelSentAt(id));

        sweeps.resendLostCancels();

        assertEquals(1, cancelsFor(id).size(), "a Cancel the broker took is not sent again");
    }

    @Test
    void aLostRowOlderThanTheWindowIsNotSentAgain() throws SQLException {
        UUID id = lostRow("TEST-sweep-too-old", SignInSweeps.CANCEL_RETRY_WINDOW.plusMinutes(1));

        sweeps.resendLostCancels();

        assertEquals(List.of(), cancelsFor(id), "the worker's own sweep has removed any unit by now");
        assertNull(cancelSentAt(id));
    }

    @Test
    void aLostRowInsideTheWindowIsSentAgain() throws SQLException {
        UUID id = lostRow("TEST-sweep-recent", SignInSweeps.CANCEL_RETRY_WINDOW.minusMinutes(1));

        sweeps.resendLostCancels();

        assertEquals(1, cancelsFor(id).size());
        assertNotNull(cancelSentAt(id));
    }

    /** An open row whose owner has been quiet well past the rule. Its own harness: one open sign-in each (V78). */
    private UUID quietRow(String label) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_sign_in (id, label, harness, state, started_by, created_at, heartbeat_at)
                VALUES (?, ?, ?, 'PENDING', 'TEST-operator', now(), now() - interval '10 minutes')
                """)) {
            ps.setObject(1, id); ps.setString(2, label); ps.setString(3, "TEST-harness-" + id);
            ps.executeUpdate();
        }
        return id;
    }

    /** A row already ended as worker_lost {@code ago}, whose Cancel never reached the broker. */
    private UUID lostRow(String label, Duration ago) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_sign_in (id, label, harness, state, reason, started_by, created_at, updated_at)
                VALUES (?, ?, ?, 'FAILED', ?, 'TEST-operator', now() - make_interval(secs => ?),
                        now() - make_interval(secs => ?))
                """)) {
            ps.setObject(1, id); ps.setString(2, label); ps.setString(3, "TEST-harness-" + id);
            ps.setString(4, HarnessSignInResult.Failed.WORKER_LOST);
            ps.setDouble(5, ago.toSeconds()); ps.setDouble(6, ago.toSeconds());
            ps.executeUpdate();
        }
        return id;
    }

    private String reason(UUID id) throws SQLException {
        return column(id, "reason", String.class);
    }

    private Object cancelSentAt(UUID id) throws SQLException {
        return column(id, "cancel_sent_at", java.time.OffsetDateTime.class);
    }

    private <T> T column(UUID id, String name, Class<T> type) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT " + name + " FROM harness_sign_in WHERE id=?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(name, type);
            }
        }
    }

    private List<HarnessSignInCommand> cancelsFor(UUID id) {
        return commands.taken.stream().filter(command -> command.signInId().equals(id.toString())).toList();
    }

    /** A broker this test can take down: a nack is what a refused send looks like to the sweep. */
    private static final class FakeCommands implements Emitter<HarnessSignInCommand> {

        final List<HarnessSignInCommand> taken = new CopyOnWriteArrayList<>();

        volatile boolean down;

        @Override
        public CompletionStage<Void> send(HarnessSignInCommand payload) {
            throw new UnsupportedOperationException("the sweep sends keyed messages");
        }

        @Override
        public <M extends Message<? extends HarnessSignInCommand>> void send(M message) {
            if (down) {
                message.nack(new IllegalStateException("TEST broker down"));
                return;
            }
            taken.add(message.getPayload());
            message.ack();
        }

        @Override public void complete() { }

        @Override public void error(Exception e) { }

        @Override public boolean isCancelled() { return false; }

        @Override public boolean hasRequests() { return true; }
    }
}
