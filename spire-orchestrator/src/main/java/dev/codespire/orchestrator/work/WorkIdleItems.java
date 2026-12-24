package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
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
 * Items of tickets that no factory label ever selected (artyomsv/code-spire#638). Every open ticket used to get an item;
 * one repository had 579 of them, and they hid the work. A new one is no longer made, and an existing one is left out of
 * the lists. Nothing is deleted: the item keeps its history and its page, and the next decision about its ticket brings
 * it back.
 */
@ApplicationScoped
class WorkIdleItems {
    private static final Logger LOG = Logger.getLogger(WorkIdleItems.class);

    /** What the rows can rule out. The history decides, because the rows do not name everything that happened. */
    private static final String UNTOUCHED = """
             AND NOT w.left_out AND w.profile_id IS NULL AND w.generation=1 AND w.workflow_status='not_eligible'
             AND NOT w.slot_reserved
             AND NOT EXISTS (SELECT 1 FROM work_item_gate g WHERE g.work_item_id=w.id)
             AND NOT EXISTS (SELECT 1 FROM work_phase_attempt a WHERE a.work_item_id=w.id)
             AND NOT EXISTS (SELECT 1 FROM factory_run r WHERE r.work_item_id=w.id)
             AND NOT EXISTS (SELECT 1 FROM work_tracker_outbox o WHERE o.work_item_id=w.id)
             AND NOT EXISTS (SELECT 1 FROM work_item_artifact f WHERE f.work_item_id=w.id)
             AND NOT \
            """ + WorkActivityPoller.NEEDS_ACTIVITY;

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;

    /** Whether a ticket with no factory label has an item that a new observation must reach. */
    boolean isKnown(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_item WHERE id=? AND NOT left_out")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Leaves out every untouched item of a source. Asked once per full pass, before the list is read. */
    void leaveOutAll(UUID source) {
        List<String> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT w.id FROM work_item w WHERE w.source_id=? " + UNTOUCHED + " ORDER BY w.id")) {
            ps.setObject(1, source);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getString(1)); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        int left = 0;
        for (String id : ids) if (leaveOut(id)) left++;
        if (left > 0) LOG.infof("Work source %s: %d work items whose ticket never had a factory label left the lists", source, left);
    }

    private boolean leaveOut(String id) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                return leaveOut(c, id);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    /** Leaves out one item when nothing ever happened to it. The caller holds the item lock and saw no factory label. */
    boolean leaveOut(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_item w WHERE w.id=? " + UNTOUCHED)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) return false; }
        }
        if (!isUntouched(c, id)) return false;
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_item SET left_out=true WHERE id=?")) {
            ps.setString(1, id);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean isUntouched(Connection c, String id) throws SQLException {
        List<EventEnvelope> history;
        try { history = store.history(c, id); }
        catch (RuntimeException unreadable) {
            LOG.debugf("Work item %s keeps its place in the lists: its history could not be read (%s)", id, unreadable.getClass().getSimpleName());
            return false; // an item whose past nobody can read may have one
        }
        if (history.isEmpty()) return false;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        return facts.stream().allMatch(WorkIdleItems::isObservationOnly);
    }

    /** An observation of a ticket with no factory label, a refused one included: no admission, decision, attempt, draft or person. */
    private static boolean isObservationOnly(WorkItemEvent fact) {
        return "POLICY_OBSERVED".equals(fact.milestone()) && "not_eligible".equals(fact.workflowStatus()) && fact.generation() == 1
                && fact.admittedProfile() == null && fact.policy().selected() == null
                && fact.policy().applied().isEmpty() && fact.policy().ignored().isEmpty() && fact.gate() == null
                && fact.preparation() == null && fact.draft() == null && fact.steps() == null
                && fact.progress().attemptId() == null && fact.progress().runs() == 0 && namesNoPerson(fact.control());
    }

    /** Registration pins the tracker's bot on every item; anything more was written by a run or a person. */
    private static boolean namesNoPerson(WorkControl control) {
        return control == null
                || control.equals(new WorkControl(null, null, null, null, null, null, null, null, control.trackerActor()));
    }
}
