package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Applies what a verify unit found (M4). The result is stored, encrypted, before it is applied, and applied at
 * most once per attempt: a redelivery finds the row already applied. A result for another run or head matches
 * no row and changes nothing.
 */
@ApplicationScoped
public class WorkVerifyResults {
    private static final Logger LOG = Logger.getLogger(WorkVerifyResults.class);
    private static final String REPORTED = "reported";
    private static final String APPLIED = "applied";
    private static final String NOT_SENT = "'pending'";
    private static final String OPEN = "'pending','sent','uncertain'";
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject WorkItemTransitions transitions;

    @Incoming("run-verifications-in")
    @Blocking
    public CompletionStage<Void> onResult(Message<RunVerification> message) {
        if (message.getPayload() instanceof RunVerification.RunWorkVerified verified) {
            try {
                apply(verified);
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "verification %s for %s could not be applied", verified.verification().attemptId(), verified.runId());
                return message.nack(failure);
            }
        }
        return message.ack();
    }

    public void apply(RunVerification.RunWorkVerified verified) {
        WorkVerification verification = verified.verification();
        String item = report(verified, OPEN);
        RunVerification.RunWorkVerified decided = verified;
        if (item == null) {
            item = reportedItem(verification.attemptId());
            // The result stored first decides: a late delivery of another outcome must not override it (review of
            // PR #184, M-1). Re-applying the stored one is what the recovery sweep does too.
            if (item != null) decided = stored(verification.attemptId(), REPORTED).orElse(verified);
        }
        if (item == null && stored(verification.attemptId(), APPLIED).filter(verified::equals).isPresent()) {
            // Delivered again, or the sweep and the message handler had the same result at the same time. Another result
            // for the same check is still named below: that one is lost.
            LOG.debugf("verification %s for %s was applied already", verification.attemptId(), verified.runId());
            return;
        }
        if (item == null) {
            LOG.warnf("verification %s for %s matches no open verify attempt; ignored", verification.attemptId(), verified.runId());
            return;
        }
        applyTo(item, decided);
    }

    /**
     * An answer that the orchestrator made itself for a check that it did not send. The lock of that decision is gone, and another
     * orchestrator can have claimed the check since. So the answer counts only while the check still waits for its send: a
     * run worker answers for one that was sent.
     */
    void applyUnsent(RunVerification.RunWorkVerified answer) {
        String item = report(answer, NOT_SENT);
        if (item == null) {
            LOG.infof("verification %s for %s was claimed or answered meanwhile; the answer %s is dropped",
                    answer.verification().attemptId(), answer.runId(), answer.verification().reason());
            return;
        }
        applyTo(item, answer);
    }

    private void applyTo(String item, RunVerification.RunWorkVerified decided) {
        UUID attempt = decided.verification().attemptId();
        var outcome = transitions.verified(item, decided);
        // An authority outage (503) is retried by the sweep; any other answer is final for this attempt.
        // A late result is accounted, not applied to the phase; its reason keeps it out of a later retry's prompt (A6).
        boolean appliedToPhase = outcome.status() == 200 && !outcome.reason().startsWith("late_result");
        if (outcome.status() != 503) applied(attempt, appliedToPhase ? null : outcome.reason());
    }

    /** Re-applies results stored before a crash between storing and applying. */
    @Scheduled(every = "${spire.work-run-interval:5s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void recover() {
        List<UUID> reported = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt_id FROM work_verify_effect WHERE state='reported' ORDER BY created_at LIMIT 20");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) reported.add(rs.getObject(1, UUID.class));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        // One row at a time: a row that cannot be applied must not starve every newer result behind it.
        for (UUID attempt : reported) {
            try {
                stored(attempt, REPORTED).ifPresent(this::apply);
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "verification %s could not be re-applied; the next sweep tries again", attempt);
            }
        }
    }

    /**
     * Stores the result once, on the attempt whose run and head it names.
     *
     * @param states the states in which the row takes this result, read under its lock
     * @return the work item, or null
     */
    private String report(RunVerification.RunWorkVerified verified, String states) {
        WorkVerification verification = verified.verification();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE work_verify_effect SET state='reported',outcome=?,reason=?,result=?
                WHERE attempt_id=? AND run_id=? AND head=? AND state IN (%s) RETURNING work_item_id
                """.formatted(states))) {
            ps.setString(1, verification.outcome().name());
            ps.setString(2, verification.reason());
            ps.setBytes(3, encryption.encrypt(mapper.writeValueAsBytes(verified), aad(verification.attemptId())));
            ps.setObject(4, verification.attemptId());
            ps.setString(5, verified.runId());
            ps.setString(6, verification.head());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Cannot encode verification " + verification.attemptId(), failure); }
    }

    /** A row stored by an earlier delivery but not yet applied: the crash window between the two. */
    private String reportedItem(UUID attempt) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT work_item_id FROM work_verify_effect WHERE attempt_id=? AND state='reported'")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** The result that was stored first, when the check is in {@code state}. */
    private java.util.Optional<RunVerification.RunWorkVerified> stored(UUID attempt, String state) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT result FROM work_verify_effect WHERE attempt_id=? AND state=?")) {
            ps.setObject(1, attempt);
            ps.setString(2, state);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return java.util.Optional.empty();
                return java.util.Optional.of(mapper.readValue(encryption.decrypt(rs.getBytes(1), aad(attempt)), RunVerification.RunWorkVerified.class));
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Cannot decode verification " + attempt, failure); }
    }

    private void applied(UUID attempt, String reason) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect SET state='applied',reason=? WHERE attempt_id=? AND state='reported'")) {
            ps.setString(1, reason);
            ps.setObject(2, attempt);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    static String aad(UUID attempt) {
        return "work-verify-result:" + attempt;
    }
}
