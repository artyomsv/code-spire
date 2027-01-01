package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.VerifyWait;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Gives up on a verify that went silent (review of PR #184). An uncertain send is never resent, and a command
 * the worker never claimed, or a result that could not be read, leaves the attempt sent for ever: builds have
 * an orphan watchdog, verify had nothing. Past its own time limit plus a grace, the attempt is reported
 * unverified, {@code verify_could_not_run}, through the normal result path, so a person sees a gate and can
 * retry or stop. A real result that arrives later matches no open row and changes nothing, and a run worker that finds the
 * command only then does not begin it ({@link VerifyWait}).
 *
 * <p>This is also what gives a silent check's slot back ({@link FactorySlots}), so no open row may be left behind. The
 * limit counts from the claim: the wait for a slot is not the check's. It is the limit that was sent, which is shorter
 * than the preparation's when the item had less time left.
 */
@ApplicationScoped
public class WorkVerifyDeadline {
    private static final Logger LOG = Logger.getLogger(WorkVerifyDeadline.class);

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkVerifyResults results;

    private record Silent(UUID attempt, String item, String run, String head, Instant claimed, Long sentLimit,
                          Instant storedEnd) {}

    @Scheduled(every = "${spire.work-verify-deadline-interval:1m}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void sweep() {
        expire(Instant.now());
    }

    /** @return how many silent attempts were reported unverified */
    int expire(Instant now) {
        int expired = 0;
        for (Silent silent : silentAttempts()) {
            try {
                if (giveUp(silent, now)) expired++;
            } catch (RuntimeException failure) {
                LOG.errorf(failure, "verify %s could not be given up; the next sweep tries again", silent.attempt());
            }
        }
        return expired;
    }

    private boolean giveUp(Silent silent, Instant now) {
        WorkItemEvent item = store.load(silent.item());
        if (!VerifyWait.isOver(endOf(silent, item), now)) return false;
        // The item began a new generation and has no build yet, so no result can name one. Nobody waits for this answer.
        if (item.progress().execution() == null) return close(silent);
        boolean isReported = results.applySilent(new RunVerification.RunWorkVerified(silent.run(), item.progress().execution().build(),
                new WorkVerification(silent.attempt(), silent.head(), WorkVerification.Outcome.UNVERIFIED, "verify_could_not_run", List.of())),
                timestamp(silent.storedEnd()));
        if (isReported) {
            LOG.warnf("verify %s for %s sent no result within its limit; reported as could not run", silent.attempt(), silent.run());
        }
        return isReported;
    }

    /** The stored end is the one that the run worker has too. A check that was sent before it was stored counts from its claim. */
    private static Instant endOf(Silent silent, WorkItemEvent item) {
        if (silent.storedEnd() != null) return silent.storedEnd();
        long limit = silent.sentLimit() != null ? silent.sentLimit() : declaredLimit(item);
        return silent.claimed().plus(VerifyWait.of(limit));
    }

    /** For a check that was sent before the limit was stored with it. */
    private static long declaredLimit(WorkItemEvent item) {
        return item.preparation() != null && item.preparation().verifyTimeoutSeconds() > 0
                ? item.preparation().verifyTimeoutSeconds() : BuildDefaults.DEFAULT_VERIFY_SECONDS;
    }

    private static Timestamp timestamp(Instant end) {
        return end == null ? null : Timestamp.from(end);
    }

    /** As with an answer, only the send that was read. */
    private boolean close(Silent silent) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_verify_effect SET state='refused',reason='work_item_changed' WHERE attempt_id=? AND "
                        + WorkVerifyResults.SAME_SEND)) {
            ps.setObject(1, silent.attempt());
            ps.setTimestamp(2, timestamp(silent.storedEnd()));
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private List<Silent> silentAttempts() {
        List<Silent> silent = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT attempt_id,work_item_id,run_id,head,COALESCE(sent_at,created_at) AS claimed_at,sent_limit_seconds,expires_at FROM work_verify_effect"
                        + " WHERE state IN ('sent','uncertain') ORDER BY claimed_at LIMIT 50");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) silent.add(new Silent(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getTimestamp(5).toInstant(), rs.getObject(6, Long.class),
                    rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant()));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return silent;
    }
}
