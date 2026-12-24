package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunCancels;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The {@code /fix} runs of a person that were recorded queued and are {@link #STALE}: not started for 30 minutes. The process
 * died between the row and the launch, or no run worker had a slot for them, as in a long drain. A review fix takes their
 * place, and each is then marked failed, as a refused dispatch is, so the loop does not wait for it for ever.
 *
 * <p>Its command can still be on the topic, so it is cancelled too. The mark, the cancel ({@link RunCancels}) and the batch
 * are one transaction: either all of them are there, or the {@code /fix} keeps its place. Nothing is sent before the commit.
 * Then {@link #holdsBack} asks for the cancels, and the batch's run is not dispatched before the broker has all of them.
 *
 * <p>A worker can still start such a run when none was up to read the cancel. Its start opens the row again, the cancel is
 * sent once more, and a batch that was not dispatched yet waits for the end of that run. When that run pushed all the same,
 * the batch's head is not the pull request's any more, so nothing is built and the item goes to its operator.
 */
@ApplicationScoped
public class StaleManualFixes {

    /** A condition on {@code factory_run}. */
    static final String STALE = "status = 'queued' AND agent_started_at IS NULL AND started_at < now() - interval '30 minutes'";

    /** The operator hears the same as for a {@code /fix} that the review waited for. */
    static final String PUSHED = "review_fix_manual_fix_pushed";

    private static final Logger LOG = Logger.getLogger(StaleManualFixes.class);

    private static final String WITHDRAWN = "Withdrawn: queued for 30 minutes and never started, so the factory's review fix took"
            + " its place.";

    private static final String REASON = "This fix did not start in time, and an automatic fix takes its place";

    @Inject
    DataSource dataSource;

    @Inject
    RunCancels cancels;

    @Inject
    WorkItemStore store;

    /** Whether the last look before the dispatch lets the batch's run go. */
    enum LastLook { MAY_GO, WAITS, HANDED_OVER }

    private record Withdrawn(String runId, boolean isCancelSent, boolean isEnded) {
    }

    /** In the transaction that records the batch. A run whose start is stored meanwhile is not {@link #STALE} and is left. */
    static void withdraw(Connection c, String reviewId) throws SQLException {
        for (String runId : failed(c, reviewId)) {
            RunCancels.record(c, runId, REASON);
        }
    }

    private static List<String> failed(Connection c, String reviewId) throws SQLException {
        List<String> runs = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED',"
                + " failure_detail = ?, ended_at = now() WHERE kind = 'FIX' AND review_id = ? AND " + STALE + " RETURNING run_id")) {
            ps.setString(1, WITHDRAWN);
            ps.setString(2, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    runs.add(rs.getString(1));
                }
            }
        }
        return runs;
    }

    /**
     * Asks for what is left to send of the cancels that this item's batch recorded, and does not wait for it: the other
     * builds of the queue come after this one. A later pass finds them sent.
     *
     * @return whether the batch's run must wait: a cancel is not taken yet, or a worker has such a run now
     */
    boolean holdsBack(String itemId) {
        for (Withdrawn run : withdrawnFor(itemId)) {
            if (!run.isCancelSent()) {
                cancels.sendSoon();
                return true;
            }
            if (!run.isEnded()) {
                LOG.infof("the review fix of %s waits: a worker started the withdrawn run %s, which is cancelled", itemId, run.runId());
                return true;
            }
        }
        return false;
    }

    /**
     * Asked again under the item's lock, in the transaction that would send the batch's run: {@link #holdsBack} was asked
     * before the forge was, and a worker's answer may have come since. A withdrawn run that pushed ends the batch here, with
     * nothing spent. An end that says nothing of a push lets the batch go: its own push expects the reviewed head.
     */
    LastLook lastLook(Connection c, List<EventEnvelope> history) throws SQLException, IOException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        if (!WorkReviewFixLifecycle.inProgress(facts)) {
            return LastLook.MAY_GO;
        }
        WorkItemEvent requested = WorkReviewFixLifecycle.request(facts);
        UUID fixId = requested.progress().attemptId();
        LastLook look = lookAt(c, fixId);
        if (look == LastLook.HANDED_OVER) {
            WorkReviewFixRows.handed(c, fixId, PUSHED, null);
            store.appendDecision(c, history, WorkReviewFixLifecycle.handed(facts.getLast(), PUSHED, requested.progress().execution()),
                    "review-fix-manual:" + fixId);
        }
        return look;
    }

    private static LastLook lookAt(Connection c, UUID fixId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bool_or(r.ended_at IS NULL), bool_or(r.pushed_ref IS NOT NULL"
                + " OR r.failure_facts LIKE '%\"pushed\":true%') FROM work_review_fix f JOIN factory_run r ON r.review_id = f.review_id"
                + " AND r.kind = 'FIX' JOIN run_cancel c ON c.run_id = r.run_id AND c.requested_at >= f.created_at"
                + " WHERE f.fix_id = ? AND f.state = 'fixing'")) {
            ps.setObject(1, fixId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                boolean isWorking = rs.getBoolean(1);
                boolean isPushed = rs.getBoolean(2);
                return isWorking ? LastLook.WAITS : isPushed ? LastLook.HANDED_OVER : LastLook.MAY_GO;
            }
        }
    }

    private List<Withdrawn> withdrawnFor(String itemId) {
        List<Withdrawn> runs = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT c.run_id, c.sent_at IS NOT NULL, r.ended_at IS NOT NULL FROM run_cancel c JOIN factory_run r ON r.run_id = c.run_id"
                        + " WHERE r.kind = 'FIX' AND r.review_id IN (SELECT f.review_id FROM work_review_fix f WHERE f.work_item_id = ?"
                        + " AND f.state = 'fixing') AND " + FactoryRunProjection.LIVE + " ORDER BY c.requested_at, c.run_id")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    runs.add(new Withdrawn(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3)));
                }
            }
            return runs;
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }
}
