package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.event.RunPublicationClaimed;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.buildstore.SealedBuildStores;
import dev.codespire.orchestrator.factory.RunCredentials;
import dev.codespire.orchestrator.provider.ScmProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** The publication permits of deliveries: made, kept encrypted on the row, and compared with what a run worker names. */
@ApplicationScoped
public class WorkDeliveryPermits {

    private static final String AAD = "work-delivery-permit:";

    @Inject
    WorkClock clock;

    @Inject
    PublicationPermitLifetime lifetime;

    @Inject
    RunCredentials credentials;

    @Inject
    SealedBuildStores stores;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /**
     * A delivery that may go out now.
     *
     * @param account the factory account that pushes
     * @param fix     the land fix that is delivered, or null
     */
    record Wanted(WorkDelivery.Effect effect, WorkItemEvent item, ScmProvider account, WorkLandFixes.Fix fix,
                  boolean reviewFix, UUID parked) {
    }

    /** Claims the delivery. The caller holds the item and the row. @return what is sent to the run worker */
    RunCommand.PublishWorkRun claim(Connection c, Wanted wanted, UUID token) throws SQLException, IOException {
        WorkDelivery.Effect effect = wanted.effect();
        RunCommand.PublishWorkRun permitted = permitted(c, wanted);
        // Why the last permit came back stays named until the push: this one may come back too.
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_delivery_effect SET state='publishing',permit=?,"
                + "permit_expires_at=?,not_before=NULL,reason='awaiting_send',wait_reason=CASE WHEN reason IN (?,?) THEN reason ELSE ? END,send_claim=? WHERE attempt_id=?")) {
            // Without the build store: its keys must be gone when an admin deletes it, and this row stays.
            ps.setBytes(1, encryption.encrypt(mapper.writeValueAsBytes(permitted), AAD + effect.attempt()));
            ps.setTimestamp(2, Timestamp.from(permitted.permit().expiresAt()));
            ps.setString(3, WorkDeliveryStores.REASON);
            ps.setString(4, WorkDeliveryStores.NOT_READY);
            ps.setString(5, wanted.parked() == null ? null : "retry_dispatch_pending");
            ps.setObject(6, token);
            ps.setObject(7, effect.attempt());
            ps.executeUpdate();
        }
        return forDispatch(c, permitted);
    }

    /** Redelivery keeps the stored permit and attaches the current store keys only for transport. */
    RunCommand.PublishWorkRun forDispatch(Connection c, RunCommand.PublishWorkRun command) throws SQLException {
        return command.withStore(stores.holding(c, command.runId(), command.runId()).orElse(null));
    }

    private RunCommand.PublishWorkRun permitted(Connection c, Wanted wanted) throws SQLException {
        WorkDelivery.Effect effect = wanted.effect();
        WorkExecution execution = wanted.item().progress().execution();
        // PostgreSQL stores microseconds. Use the same exact boundary in storage and on the wire.
        Instant issued = clock.now().truncatedTo(ChronoUnit.MICROS);
        Instant expires = isInAStore(c, effect.run()) ? lifetime.expiryOfStored(issued) : lifetime.expiryOf(issued);
        WorkPublicationPermit permit = new WorkPublicationPermit(execution.build(), effect.attempt(), execution.head(),
                issued, expires,
                wanted.item().policy().limits().protectedPaths().stream().sorted().toList());
        // The push may land only while the item branch is still at the approved head, and excuses only the base tip the
        // land effect read.
        if (wanted.fix() != null) {
            permit = permit.onExistingBranch(wanted.fix().approvedHead(), wanted.fix().baseTip());
        }
        if (wanted.reviewFix()) permit = permit.forReviewFix();
        if (wanted.parked() != null) permit = permit.afterParking(wanted.parked());
        ScmProvider account = wanted.account();
        return new RunCommand.PublishWorkRun(effect.run(), permit,
                credentials.packScm(effect.run(), account.botUsername(), account.secret()));
    }

    private static boolean isInAStore(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM factory_run WHERE run_id = ? AND held_store_id IS NOT NULL")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    void acknowledge(javax.sql.DataSource dataSource, RunPublicationClaimed notice) {
        io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().run(() -> {
            try (var c = dataSource.getConnection()) {
                if (!isCurrent(c, new Identity(notice.runId(), notice.deliveryAttemptId(), notice.permitIssuedAt()))) return;
                try (var ps = c.prepareStatement("UPDATE work_delivery_effect SET reason='publication_claimed' WHERE attempt_id=?")) {
                    ps.setObject(1, notice.deliveryAttemptId());
                    ps.executeUpdate();
                }
            } catch (SQLException | java.io.IOException failure) {
                throw new IllegalStateException("Cannot record publication claim", failure);
            }
        });
    }

    /** Whether the delivery still waits for the permit that this message names. The row is held if it does. */
    boolean isCurrent(Connection c, RunWorkStoreUnavailable unanswered) throws SQLException, IOException {
        return isCurrent(c, new Identity(unanswered.runId(), unanswered.attemptId(), unanswered.permitIssuedAt()));
    }

    private record Identity(String runId, UUID deliveryAttemptId, Instant permitIssuedAt) {}

    private boolean isCurrent(Connection c, Identity unanswered) throws SQLException, IOException {
        if (unanswered.permitIssuedAt() == null) return false; // Older acknowledgements cannot identify a renewal.
        UUID attempt = unanswered.deliveryAttemptId();
        try (PreparedStatement ps = c.prepareStatement("SELECT permit FROM work_delivery_effect WHERE attempt_id = ?"
                + " AND run_id = ? AND state = 'publishing' AND permit IS NOT NULL FOR UPDATE")) {
            ps.setObject(1, attempt);
            ps.setString(2, unanswered.runId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && mapper.readValue(encryption.decrypt(rs.getBytes(1), AAD + attempt),
                        RunCommand.PublishWorkRun.class).permit().issuedAt().equals(unanswered.permitIssuedAt());
            }
        }
    }
}
