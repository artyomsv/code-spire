package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.orchestrator.pipeline.KafkaSends;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The closing rules of the sign-in pass that no worker will apply: a prompt whose code ran out with no word from its
 * worker, and a sign-in whose owner went quiet, with the Cancel that tells the workers to drop its unit.
 *
 * <p>The lost-sign-in rules are kept apart, so a failure in one never stops the other or the re-sends after them; the
 * next pass tries again.
 */
@ApplicationScoped
public class SignInSweeps {

    private static final Logger LOG = Logger.getLogger(SignInSweeps.class);

    /** How long past a code's expiry the worker has to say so itself before the row is closed here. */
    static final Duration EXPIRY_GRACE = Duration.ofMinutes(2);

    /**
     * How long a lost sign-in's Cancel is re-sent. The run worker's own sweep removes any sign-in unit older than
     * this (its ABANDONED_AFTER), so a Cancel later than that has nothing left to remove.
     */
    static final Duration CANCEL_RETRY_WINDOW = Duration.ofMinutes(30);

    @Inject DataSource dataSource;
    @Inject SignInHeartbeats heartbeats;

    @Inject @Channel("harness-sign-in-commands-out")
    Emitter<HarnessSignInCommand> commands;

    /**
     * One pass. The Cancels still owed go before the new lost rows, so a Cancel that fails in this pass waits for the
     * next one rather than being tried twice in a row.
     */
    void run() {
        closeExpiredPrompts();
        guarded("the lost sign-ins' cancel re-send", this::resendLostCancels);
        guarded("the worker-lost sweep", () -> {
            Instant floor = heartbeats.processStartedAt();
            endLost(heartbeats.quiet(floor), floor);
        });
    }

    /**
     * Ends each quiet sign-in as {@code worker_lost}, then tells the workers to drop its unit. The row is closed
     * FIRST and the Cancel follows only for a row this pass closed, so a beat that landed in between keeps the
     * sign-in and its unit, and the worker's own "cancelled" answer meets a closed row and changes nothing.
     */
    void endLost(List<UUID> candidates, Instant floor) {
        for (UUID id : candidates) {
            if (!heartbeats.markLost(id, floor)) continue;
            LOG.warnf("sign-in %s ended as worker_lost: its run worker sent nothing for %ss", id,
                    SignInHeartbeats.LOST_AFTER.toSeconds());
            sendCancel(id);
        }
    }

    /**
     * Sends the Cancel again for every lost sign-in whose Cancel never reached the broker, while a unit could still
     * be left: a unit left behind holds the seat's sign-in until a worker removes it.
     */
    void resendLostCancels() {
        for (UUID id : unsentCancels()) {
            sendCancel(id);
        }
    }

    /** Marks the Cancel sent only once the broker took it; a failed send leaves it owed to the next pass. */
    private void sendCancel(UUID id) {
        try {
            KafkaSends.sendAndAwait(commands, id.toString(),
                    new HarnessSignInCommand.Cancel(id.toString(), HarnessSignInResult.Failed.WORKER_LOST),
                    "harness sign-in cancel for " + id);
        } catch (RuntimeException undelivered) {
            LOG.warnf("the cancel for lost sign-in %s could not be sent and is tried again on the next pass (%s)", id,
                    undelivered.getClass().getSimpleName());
            return;
        }
        execute("UPDATE harness_sign_in SET cancel_sent_at=now() WHERE id=?", ps -> ps.setObject(1, id));
    }

    private List<UUID> unsentCancels() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT id FROM harness_sign_in
                 WHERE state='FAILED' AND reason=? AND cancel_sent_at IS NULL
                   AND updated_at >= now() - make_interval(secs => ?)
                """)) {
            ps.setString(1, HarnessSignInResult.Failed.WORKER_LOST);
            ps.setDouble(2, CANCEL_RETRY_WINDOW.toSeconds());
            List<UUID> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rs.getObject("id", UUID.class));
            }
            return rows;
        } catch (SQLException failure) {
            throw new IllegalStateException("The lost sign-ins' unsent cancels could not be read", failure);
        }
    }

    /**
     * A prompt whose code has run out, and whose worker's own "expired" never arrived, would stay on screen for
     * ever. The grace covers the worker reporting it the ordinary way first.
     */
    private void closeExpiredPrompts() {
        execute("""
                UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now()
                 WHERE state='PROMPTED' AND expires_at < ?
                """, ps -> {
            ps.setString(1, HarnessSignInResult.Failed.EXPIRED);
            ps.setTimestamp(2, Timestamp.from(Instant.now().minus(EXPIRY_GRACE)));
        });
    }

    private static void guarded(String what, Runnable rule) {
        try {
            rule.run();
        } catch (RuntimeException failure) {
            LOG.warnf("%s failed and is tried again on the next pass (%s: %s)", what,
                    failure.getClass().getSimpleName(), failure.getMessage());
        }
    }

    private interface Binder { void bind(PreparedStatement ps) throws SQLException; }

    private void execute(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("A sign-in could not be updated", failure);
        }
    }
}
