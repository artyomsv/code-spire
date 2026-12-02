package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.pipeline.KafkaSends;
import io.quarkus.narayana.jta.QuarkusTransaction;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Signing a harness in, from the operator's side (M3.5 part F).
 *
 * <p>A sign-in lives in its own table until the vendor has actually answered. It becomes a pool member
 * only on the way out — a half-filled {@code harness_credential} row would be visible to the rotation
 * query, and a member with no secret is one a run can select and then fail on.
 */
@ApplicationScoped
public class HarnessSignIns {

    private static final Logger LOG = Logger.getLogger(HarnessSignIns.class);

    /**
     * How long a unit may wait for a person.
     *
     * <p>The vendor states a 15-minute code. This is the deployment's own ceiling and is deliberately
     * a little shorter: a unit that outlives the code it is waiting on is a container held open for a
     * code that can no longer be typed.
     */
    static final Duration MAX_WAIT = Duration.ofMinutes(14);

    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject HarnessCredentialPool pool;
    @Inject SignInHeartbeats heartbeats;

    /**
     * Which image drives which harness's sign-in.
     *
     * <p>The same map dispatch reads, so the CLI that holds the credential is the CLI that will use
     * it. A harness this deployment has no image for cannot be signed in, and says so before a
     * container starts rather than after one fails.
     */
    @Inject FactoryConfig config;

    @Inject @Channel("harness-sign-in-commands-out")
    Emitter<HarnessSignInCommand> commands;

    /** What a screen shows. Never a secret: the code authorises nothing without the account holder. */
    public record View(UUID id, String label, String harness, String state, String verificationUri,
                       String userCode, Instant expiresAt, String reason, UUID credentialId, String step,
                       Instant stepAt, Instant heartbeatAt) {}

    /** A refusal a screen maps to a sentence, or the sign-in that started. */
    public record Started(View view, String refusal) {}

    /**
     * Starts one, unless this harness already has one in progress.
     *
     * <p>One at a time per harness, because two units racing for one seat is two codes on one screen
     * and a coin toss over which credential is stored.
     */
    public Started start(String label, String harness, String actor) {
        UUID id = UUID.randomUUID();
        // Stored as the row's own start time and sent with every start, so the wait is counted from the
        // operator's press however late, or however often, the start is delivered.
        Instant requested = Instant.now();
        if (HarnessRefusals.refusesSubscription(harness)) return new Started(null, HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED);
        String image = config.configuredAgentImages().get(harness);
        if (image == null) return new Started(null, "harness_unconfigured");
        // COMMIT FIRST, then publish. The earlier order inserted the row, awaited the broker and
        // committed last, which meant a fast Prompted could arrive while the row was still invisible to
        // every other transaction: the update matched nothing, the consumer acknowledged it, and the
        // operator waited for a code that had already been printed and thrown away. It also held a
        // database transaction open across a network round trip.
        Started opened = QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (inProgress(c, harness).isPresent()) return new Started(null, "sign_in_already_running");
                if (pool.hasLabel(c, label)) return new Started(null, "harness_credential_label_taken");
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO harness_sign_in (id, label, harness, state, started_by, created_at)
                        VALUES (?, ?, ?, 'PENDING', ?, ?)
                        """)) {
                    ps.setObject(1, id); ps.setString(2, label); ps.setString(3, harness); ps.setString(4, actor);
                    ps.setTimestamp(5, Timestamp.from(requested));
                    ps.executeUpdate();
                }
                return new Started(read(c, id).orElseThrow(), null);
            } catch (SQLException failure) {
                // 23505 is V78's unique partial index: another request opened a sign-in for this
                // harness between the check above and this insert. The check gives the good refusal in
                // the ordinary case; only the index can exclude a concurrent one, so its violation
                // becomes the SAME refusal rather than a 500 the screen cannot explain.
                if ("23505".equals(failure.getSQLState())) return new Started(null, "sign_in_already_running");
                throw new IllegalStateException("The sign-in could not be started", failure);
            }
        });
        if (opened.refusal() != null) return opened;

        // The row is committed and visible, so whatever comes back has somewhere to land. What is NOT
        // claimed: that a publish which fails leaves nothing behind. It leaves a PENDING row, which the
        // screen shows and the operator cancels — visible, rather than a unit nobody knows about.
        try {
            KafkaSends.sendAndAwait(commands, id.toString(),
                    new HarnessSignInCommand.Start(id.toString(), harness, image, MAX_WAIT.toSeconds(), requested,
                            START_WITHIN.toSeconds()),
                    "harness sign-in start for " + id);
        } catch (RuntimeException undelivered) {
            LOG.errorf(undelivered, "sign-in %s could not be asked for", id);
            failed(new dev.codespire.contract.event.HarnessSignInResult.Failed(id.toString(),
                    HarnessSignInResult.Failed.UNIT_FAILED, "the sign-in could not be started"));
            return new Started(null, "sign_in_unit_failed");
        }
        return opened;
    }

    /**
     * How long a start may go unanswered before it is sent again.
     *
     * <p>Longer than a consumer group takes to hand a partition to a restarted worker, which is where
     * a start used to vanish: the worker read only new records, and one sent while it was rejoining was
     * never read, leaving the sign-in PENDING for ever (review of PR #168).
     */
    static final Duration RESEND_AFTER = Duration.ofSeconds(45);

    /**
     * How long after the press a worker may still OPEN a unit. Sent with every start, so the worker and
     * this class use one number (review of PR #168).
     *
     * <p>Much shorter than {@link #MAX_WAIT}, which is how long a PERSON may take. It has to be short
     * because a worker that cannot start a unit says nothing — another worker may hold it — so the
     * deadline below is the only way the operator of a broken worker hears anything.
     */
    static final Duration START_WITHIN = Duration.ofMinutes(4);

    /**
     * When a sign-in that still shows no code is ended as not started: the start window, plus room for
     * the code to cross the bus. A worker opens a unit only if it can print the code inside the window.
     */
    static final Duration UNCLAIMED_DEADLINE = START_WITHIN.plusMinutes(2);

    /**
     * Re-sends every start nobody has picked up, and fails the ones whose wait has run out.
     *
     * <p>Safe to repeat: the start carries the original request time, so the worker gives it only the
     * time left and opens nothing once that is gone; and a worker already running the unit ignores the
     * repeat. The two exits here are the only ways a PENDING row ends without a worker — which is the
     * point: before this, nothing ended one.
     */
    @io.quarkus.scheduler.Scheduled(every = "${spire.harness-sign-in-retry-interval:30s}", delayed = "30s",
            concurrentExecution = io.quarkus.scheduler.Scheduled.ConcurrentExecution.SKIP)
    void resendUnclaimed() {
        closeExpiredPrompts();
        sweepLost();
        for (Unclaimed row : unclaimed(Instant.now().minus(RESEND_AFTER))) {
            if (row.ownerBeating()) continue;
            String image = config.configuredAgentImages().get(row.harness());
            boolean windowClosed = !row.requestedAt().plus(START_WITHIN).isAfter(Instant.now());
            if (row.requestedAt().plus(UNCLAIMED_DEADLINE).isBefore(Instant.now()) || image == null) {
                failUnclaimed(row.id(), image == null ? "harness_unconfigured" : HarnessSignInResult.Failed.NOT_STARTED);
                continue;
            }
            // Past the start window a worker drops the start unopened, so sending it is only noise. The row
            // stays PENDING until the deadline above, which leaves room for a code already on its way. A row
            // whose owner beat recently has a unit, so a re-send only makes the other workers refuse it; it
            // still meets the deadline above.
            if (windowClosed || row.ownerBeating()) continue;
            try {
                KafkaSends.sendAndAwait(commands, row.id().toString(), new HarnessSignInCommand.Start(
                        row.id().toString(), row.harness(), image, MAX_WAIT.toSeconds(), row.requestedAt(),
                        START_WITHIN.toSeconds()),
                        "harness sign-in re-send for " + row.id());
            } catch (RuntimeException undelivered) {
                // The next pass tries again; the row keeps its own deadline either way.
                LOG.warnf("sign-in %s could not be re-sent (%s)", row.id(), undelivered.getClass().getSimpleName());
            }
        }
    }

    /**
     * A prompt whose code has run out, and whose worker's own "expired" never arrived, would stay on screen for
     * ever. The grace covers the worker reporting it the ordinary way first.
     */
    private void closeExpiredPrompts() {
        update("""
                UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now()
                 WHERE state='PROMPTED' AND expires_at < ?
                """, ps -> {
            ps.setString(1, HarnessSignInResult.Failed.EXPIRED);
            ps.setTimestamp(2, Timestamp.from(Instant.now().minus(EXPIRY_GRACE)));
        });
    }

    /**
     * The worker-lost sweep, kept apart so a failure in it never stops the re-sends and deadlines after it. The
     * next pass tries again.
     */
    private void sweepLost() {
        try {
            Instant floor = heartbeats.processStartedAt();
            endLost(heartbeats.quiet(floor), floor);
        } catch (RuntimeException failure) {
            LOG.warnf("the worker-lost sweep failed and is tried again on the next pass (%s: %s)",
                    failure.getClass().getSimpleName(), failure.getMessage());
        }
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
            try {
                KafkaSends.sendAndAwait(commands, id.toString(),
                        new HarnessSignInCommand.Cancel(id.toString(), HarnessSignInResult.Failed.WORKER_LOST),
                        "harness sign-in cancel for " + id);
            } catch (RuntimeException undelivered) {
                // The row is already closed and no later pass sees it again: a unit left behind stays until a
                // worker removes it. Not re-sent, because a second close would need the row to be open.
                LOG.warnf("the cancel for lost sign-in %s could not be sent (%s)", id,
                        undelivered.getClass().getSimpleName());
            }
        }
    }

    /** How long past a code's expiry the worker has to say so itself before the row is closed here. */
    static final Duration EXPIRY_GRACE = Duration.ofMinutes(2);

    private record Unclaimed(UUID id, String harness, Instant requestedAt, boolean ownerBeating) {}

    /**
     * Fails a row only if it is STILL waiting for a worker when the write runs.
     *
     * <p>The list of unclaimed rows was read a moment earlier; a prompt that landed since then has
     * given the row an expiry and its own two-minute grace, and ordinary {@link #fail} accepts a
     * PROMPTED row too — so it would have ended a sign-in the operator was about to approve
     * (review of PR #168).
     */
    private void failUnclaimed(UUID id, String reason) {
        update("""
                UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now()
                 WHERE id=? AND state='PENDING'
                """, ps -> { ps.setString(1, reason); ps.setObject(2, id); });
    }

    private java.util.List<Unclaimed> unclaimed(Instant before) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                """
                SELECT id, harness, created_at,
                       coalesce(heartbeat_at >= now() - make_interval(secs => ?), false) AS owner_beating
                  FROM harness_sign_in
                 WHERE state='PENDING' AND created_at < ?
                """)) {
            ps.setDouble(1, SignInHeartbeats.LOST_AFTER.toSeconds());
            ps.setTimestamp(2, Timestamp.from(before));
            java.util.List<Unclaimed> rows = new java.util.ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(new Unclaimed(rs.getObject("id", UUID.class), rs.getString("harness"),
                        rs.getTimestamp("created_at").toInstant(), rs.getBoolean("owner_beating")));
            }
            return rows;
        } catch (SQLException failure) {
            throw new IllegalStateException("The waiting sign-ins could not be read", failure);
        }
    }

    /** Where the unit has got to, as its owner reports it. Also the owner's heartbeat. */
    public void progress(HarnessSignInResult.Progress progress) {
        heartbeats.record(progress);
    }

    /** What the operator must do. Written straight through: the screen is polling for exactly this. */
    public void prompted(HarnessSignInResult.Prompted result) {
        update("""
                UPDATE harness_sign_in
                   SET state='PROMPTED', verification_uri=?, user_code=?, expires_at=?, updated_at=now()
                 WHERE id=? AND state='PENDING'
                """, ps -> {
            ps.setString(1, result.verificationUri());
            ps.setString(2, result.userCode());
            ps.setTimestamp(3, Timestamp.from(result.expiresAt()));
            ps.setObject(4, UUID.fromString(result.signInId()));
        });
    }

    /**
     * Turns a finished sign-in into a pool member.
     *
     * <p>The sealed bytes are opened here and nowhere else, and only to check the one field that has
     * been measured. A sign-in that came back as an API key is refused rather than stored under the
     * wrong kind: a subscription member that is really a key would be selected for subscription work
     * and then bill per token, which is the one thing this part exists to stop.
     */
    public void completed(HarnessSignInResult.Completed result) {
        UUID id = UUID.fromString(result.signInId());
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                // FOR UPDATE: a cancel committing between this read and the write below used to be
                // overwritten, so a completion could resurrect a sign-in somebody had already declined
                // and store the credential anyway. Both terminal decisions now queue on this row.
                Optional<View> pending = readForUpdate(c, id);
                if (pending.isEmpty() || !OPEN.contains(pending.get().state())) {
                    // Two cases, one rule: a sign-in that already became a member, and one the operator
                    // cancelled or that already failed. Only a sign-in still waiting may become a
                    // credential — otherwise a late delivery stores the very thing somebody declined,
                    // or a second member ends up holding the same seat, which the lease cannot
                    // reconcile and nothing afterwards can repair.
                    LOG.infof("ignoring a completion for sign-in %s, which is %s", id,
                            pending.map(View::state).orElse("gone"));
                    return;
                }
                // A row opened before start refused this harness: closed by name, before the sealed file is opened.
                if (HarnessRefusals.refusesSubscription(pending.get().harness())) {
                    fail(c, id, HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED);
                    return;
                }
                String body = encryption.decryptString(result.sealedAuth(), HarnessSignInResult.sealedAad(result.signInId()));
                // Judged on the SEALED BYTES, not on what the result claimed. The claim is a
                // convenience for the wire; deciding a credential's kind from it means deciding from a
                // field beside the thing it describes, and the two can disagree. What must never happen
                // is a per-token key stored as a subscription: it would be billed as an asserted zero
                // while the vendor charged for every token, and both look like a pool member afterwards.
                String mode = SignInFiles.topLevelAuthMode(body);
                if (mode == null || SignInFiles.isApiKeyMode(mode)) {
                    fail(c, id, HarnessSignInResult.Failed.WRONG_MODE);
                    return;
                }
                // One seat per account. Signing in again to an account that has a seat replaces that
                // seat's file: it is how an expired seat is renewed. A second seat would share the one
                // subscription's limits while looking like more, and keep the older, expiring copy in use.
                Optional<String> account = SignInFiles.accountOf(body);
                if (account.isEmpty()) {
                    fail(c, id, "subscription_unidentified");
                    return;
                }
                Optional<UUID> existing = pool.seatFor(c, pending.get().harness(), account.orElseThrow());
                if (existing.isPresent()) {
                    pool.replaceSubscription(c, existing.orElseThrow(), body);
                    try (PreparedStatement ps = c.prepareStatement("""
                            UPDATE harness_sign_in SET state='COMPLETE', credential_id=?, updated_at=now() WHERE id=?
                            """)) {
                        ps.setObject(1, existing.orElseThrow()); ps.setObject(2, id); ps.executeUpdate();
                    }
                    return;
                }
                if (pool.hasLabel(c, pending.get().label())) {
                    // Taken by an ordinary key while this person was approving. Refusing by name beats
                    // letting the unique constraint throw, because that throw used to be swallowed:
                    // the credential was lost and the row stayed open with nothing said.
                    fail(c, id, "harness_credential_label_taken");
                    return;
                }
                // The check above narrows the window; it cannot close it, because an ordinary key can
                // be added between that read and this insert. A savepoint is what makes the collision
                // answerable: in PostgreSQL a failed statement aborts the whole transaction, so without
                // one there would be no way to mark the sign-in failed after catching it — which is
                // exactly how the credential used to be lost with the row left open.
                UUID credential = addSeat(c, id, pending.get(), body);
                if (credential == null) return;
                try (PreparedStatement ps = c.prepareStatement("""
                        UPDATE harness_sign_in SET state='COMPLETE', credential_id=?, updated_at=now() WHERE id=?
                        """)) {
                    ps.setObject(1, credential); ps.setObject(2, id); ps.executeUpdate();
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("The sign-in could not be stored", failure);
            }
        });
    }

    /** Stores the seat under a savepoint, or closes the sign-in by name and answers null. */
    private UUID addSeat(Connection c, UUID id, View pending, String body) throws SQLException {
        java.sql.Savepoint attempt = c.setSavepoint("subscription");
        try {
            UUID credential = pool.addSubscription(c, pending.label(), pending.harness(), body);
            c.releaseSavepoint(attempt);
            return credential;
        } catch (SQLException collision) {
            if (!"23505".equals(collision.getSQLState())) throw collision;
            c.rollback(attempt);
            fail(c, id, "harness_credential_label_taken");
            return null;
        } catch (IllegalStateException refused) {
            // The pool's own refusal, should the completion's guard ever be bypassed: the row is closed, not left open.
            if (!HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED.equals(refused.getMessage())) throw refused;
            c.rollback(attempt);
            fail(c, id, HarnessPolicy.SUBSCRIPTION_NOT_ALLOWED);
            return null;
        }
    }

    /** The states a sign-in may still be completed from. Anything else has already been decided. */
    private static final java.util.Set<String> OPEN = java.util.Set.of("PENDING", "PROMPTED");

    public void failed(HarnessSignInResult.Failed result) {
        UUID id = UUID.fromString(result.signInId());
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) { fail(c, id, result.cause()); }
            catch (SQLException failure) { throw new IllegalStateException("The sign-in could not be recorded", failure); }
        });
    }

    private void fail(Connection c, UUID id, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now()
                 WHERE id=? AND state IN ('PENDING','PROMPTED')
                """)) {
            ps.setString(1, reason); ps.setObject(2, id); ps.executeUpdate();
        }
    }

    /** The sign-in a screen is watching, if there is one. */
    public Optional<View> inProgress(String harness) {
        try (Connection c = dataSource.getConnection()) { return inProgress(c, harness); }
        catch (SQLException failure) { throw new IllegalStateException("The sign-in could not be read", failure); }
    }

    public Optional<View> get(UUID id) {
        try (Connection c = dataSource.getConnection()) { return read(c, id); }
        catch (SQLException failure) { throw new IllegalStateException("The sign-in could not be read", failure); }
    }

    /** Stops one the operator gave up on, and tells the worker so the container does not sit waiting. */
    public boolean cancel(UUID id, String reason) {
        KafkaSends.sendAndAwait(commands, id.toString(), new HarnessSignInCommand.Cancel(id.toString(), reason),
                "harness sign-in cancel for " + id);
        // Guarded on the state AND on the same row a completion locks, so the two cannot both win.
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (readForUpdate(c, id).filter(open -> OPEN.contains(open.state())).isEmpty()) return false;
                try (PreparedStatement ps = c.prepareStatement("""
                        UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now() WHERE id=?
                        """)) {
                    ps.setString(1, HarnessSignInResult.Failed.CANCELLED); ps.setObject(2, id);
                    return ps.executeUpdate() == 1;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("The sign-in could not be cancelled", failure);
            }
        });
    }

    private Optional<View> inProgress(Connection c, String harness) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + VIEW_COLUMNS + """
                  FROM harness_sign_in
                 WHERE harness=? AND state IN ('PENDING','PROMPTED')
                 ORDER BY created_at DESC LIMIT 1
                """)) {
            ps.setString(1, harness);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(view(rs)) : Optional.empty(); }
        }
    }

    /** The same read, holding the row until this transaction ends. Terminal decisions queue on it. */
    private Optional<View> readForUpdate(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + VIEW_COLUMNS + """
                  FROM harness_sign_in WHERE id=? FOR UPDATE
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(view(rs)) : Optional.empty(); }
        }
    }

    private Optional<View> read(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + VIEW_COLUMNS + """
                  FROM harness_sign_in WHERE id=?
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(view(rs)) : Optional.empty(); }
        }
    }

    private static final String VIEW_COLUMNS = "id, label, harness, state, verification_uri, user_code, expires_at,"
            + " reason, credential_id, step, step_at, heartbeat_at ";

    private static View view(ResultSet rs) throws SQLException {
        return new View(rs.getObject("id", UUID.class), rs.getString("label"), rs.getString("harness"),
                rs.getString("state"), rs.getString("verification_uri"), rs.getString("user_code"),
                instant(rs, "expires_at"), rs.getString("reason"), rs.getObject("credential_id", UUID.class),
                rs.getString("step"), instant(rs, "step_at"), instant(rs, "heartbeat_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private interface Binder { void bind(PreparedStatement ps) throws SQLException; }

    private int update(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            return ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The sign-in could not be updated", failure);
        }
    }
}
