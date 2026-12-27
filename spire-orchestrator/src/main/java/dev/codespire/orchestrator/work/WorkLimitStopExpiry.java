package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Ends the builds of an item that stopped at a limit when nobody raised its limits within the item's own approval lifetime
 * (artyomsv/code-spire#755). A verify gate expires, but such a stop has no gate, and its build would hold a disk with no
 * end. Only the hold rows are written ({@link WorkRunHoldOutbox}); the item keeps its state.
 */
@ApplicationScoped
public class WorkLimitStopExpiry {
    private static final Logger LOG = Logger.getLogger(WorkLimitStopExpiry.class);
    private static final int PAGE = 100;

    @Inject DataSource dataSource;
    @Inject WorkClock clock;
    @Inject WorkItemTransitions transitions;

    /** An item that may still have a build to end, and its place in the reading order. */
    private record Waiting(String id, Timestamp updatedAt) {}

    @Scheduled(every = "${spire.work-limit-stop-interval:60s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void sweep() {
        Waiting after = new Waiting("", Timestamp.from(Instant.EPOCH));
        List<Waiting> page;
        do {
            page = page(after);
            for (Waiting item : page) {
                try {
                    endWhenPast(item.id());
                } catch (RuntimeException failure) {
                    LOG.warnf(failure, "work item %s: the builds of its stop at a limit could not be ended; the next pass tries again", item.id());
                }
            }
            if (!page.isEmpty()) after = page.getLast();
        } while (page.size() == PAGE); // An item whose time has not come must not hide the newer ones.
    }

    /**
     * Until when the builds of an item that stopped at a limit are kept; null when the item is not in such a stop. The time
     * runs from the stop itself, so a policy that is saved later does not move it.
     */
    static Instant keptUntil(List<EventEnvelope> history) {
        if (history.isEmpty() || !WorkRunHoldOutbox.stoppedAtLimit((WorkItemEvent) history.getLast().payload())) return null;
        for (EventEnvelope event : history.reversed()) {
            WorkItemEvent item = (WorkItemEvent) event.payload();
            if (WorkRunHoldOutbox.stoppedAtLimit(item) && "WORK_ITEM_REFUSED".equals(item.milestone()))
                return event.occurredAt().plusSeconds(item.policy().limits().gateTtlSeconds());
        }
        return null;
    }

    private void endWhenPast(String id) {
        transitions.underLock(id, (c, history, item) -> {
            Instant keptUntil = keptUntil(history);
            if (keptUntil != null && !clock.now().isBefore(keptUntil)) WorkRunHoldOutbox.holdRunsOf(c, id);
            return null;
        });
    }

    private List<Waiting> page(Waiting after) {
        List<Waiting> page = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT w.id, w.updated_at FROM work_item w
                      WHERE w.workflow_status='stopped' AND w.reason='policy_cap_reached' AND (w.updated_at, w.id) > (?, ?)
                        AND EXISTS (SELECT FROM work_run_effect e
                                     WHERE e.work_item_id=w.id AND e.run_id IS NOT NULL AND e.preparation_binding IS NOT NULL
                                       AND NOT EXISTS (SELECT FROM work_run_hold_outbox h WHERE h.run_id=e.run_id))
                      ORDER BY w.updated_at, w.id LIMIT ?
                     """)) {
            ps.setTimestamp(1, after.updatedAt());
            ps.setString(2, after.id());
            ps.setInt(3, PAGE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) page.add(new Waiting(rs.getString(1), rs.getTimestamp(2)));
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return page;
    }
}
