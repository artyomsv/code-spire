package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.RunSends;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Work that a run worker gave back, because the build that it needs is on another host (artyomsv/code-spire#680). Nothing was
 * started, so the work waits again with its old age, and the queue sends it to a host that can read the build.
 */
@ApplicationScoped
public class WorkMisplaced {

    /** On the page of the run until it is sent again. It promises nothing, because its item can end before that. */
    static final String DETAIL = "The run worker that got it cannot read the build it starts from, so it was not started there."
            + " Its work item says what happens next.";

    /**
     * It waits for a host from now on. With no worker known the older start of that wait stays, because there the work goes back
     * and forth, and only this counts it ({@link WorkHostWait}).
     */
    private static final String GOES_BACK = " SET state = 'pending', reason = NULL, given_back_at = now(), waits_for_host_since ="
            + " CASE WHEN NOT EXISTS (SELECT 1 FROM run_worker) THEN waits_for_host_since END";

    private static final Logger LOG = Logger.getLogger(WorkMisplaced.class);

    @Inject
    DataSource dataSource;

    @Inject
    RunSends sends;

    /**
     * A message that comes twice, or late, finds work that does not wait for this answer, and leaves it as it is. A check names
     * the end that its command had, and a build the moment of its send: each send has another one.
     */
    public void onHeldElsewhere(RunWorkHeldElsewhere given) {
        boolean isBack = QuarkusTransaction.requiringNew().call(() -> takenBack(given));
        LOG.infof("Run %s: a run worker said which hosts can read the build %s; the work %s", given.runId(), given.heldRunId(),
                isBack ? "waits again, because that worker cannot" : "stays as it is");
    }

    private boolean takenBack(RunWorkHeldElsewhere given) {
        try (Connection c = dataSource.getConnection()) {
            lockItem(c, given);
            // The row of the run worker is the truth. Also when nothing goes back: an old row then learns its place. A late answer
            // names an old place, and its own number says so.
            if (HostPlace.isValid(given.place())) {
                sends.heldAt(given);
            } else {
                LOG.warnf("Run %s: the run worker named no valid host for the build %s; its place stays as it was",
                        given.runId(), given.heldRunId());
            }
            // A build that names itself only says where it is (a sweep of its run worker): no build starts from itself.
            boolean isAboutItself = given.runId().equals(given.heldRunId());
            return isCheckBack(c, given) || !isAboutItself && isRunBack(given) && isBuildBack(c, given);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private boolean isRunBack(RunWorkHeldElsewhere given) {
        return sends.record(RunSends.Answer.GIVEN_BACK, new RunSends.Send(given.runId(), given.dispatchedAt()), DETAIL);
    }

    /** As every other writer of these rows does. */
    private static void lockItem(Connection c, RunWorkHeldElsewhere given) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM work_item WHERE id IN (SELECT work_item_id FROM"
                + " work_verify_effect WHERE attempt_id = ? UNION SELECT work_item_id FROM work_run_effect WHERE attempt_id = ?)"
                + " FOR NO KEY UPDATE")) {
            ps.setObject(1, given.attemptId());
            ps.setObject(2, given.attemptId());
            ps.executeQuery().close();
        }
    }

    /**
     * Its end and its slot begin again when it is sent again. The time that it was made stays, so it keeps its turn. A check says
     * nothing when it starts, so only its end tells a check that runs now from the send that this answers.
     */
    private static boolean isCheckBack(Connection c, RunWorkHeldElsewhere given) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_verify_effect" + GOES_BACK + ", sent_at = NULL, sent_limit_seconds = NULL, expires_at = NULL, dispatched_to = NULL, dispatched_partition = NULL"
                + " WHERE attempt_id = ? AND run_id = ? AND state IN ('sent', 'uncertain')"
                + " AND (CAST(? AS timestamptz) IS NULL OR expires_at = CAST(? AS timestamptz))")) {
            Timestamp end = given.expiresAt() == null ? null : Timestamp.from(given.expiresAt());
            ps.setObject(1, given.attemptId());
            ps.setString(2, given.runId());
            ps.setTimestamp(3, end);
            ps.setTimestamp(4, end);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * Only after {@link #isRunBack}, which knows the send, and under the lock of the item, which a claim takes too. No send is
     * left in the row: an older orchestrator that sends it next writes none.
     */
    private static boolean isBuildBack(Connection c, RunWorkHeldElsewhere given) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_run_effect" + GOES_BACK
                + ", dispatched_at = NULL WHERE attempt_id = ? AND run_id = ? AND state IN ('sent', 'uncertain') AND result_payload IS NULL")) {
            ps.setObject(1, given.attemptId());
            ps.setString(2, given.runId());
            return ps.executeUpdate() == 1;
        }
    }
}
