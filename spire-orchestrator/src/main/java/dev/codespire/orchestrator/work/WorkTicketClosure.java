package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkTicket;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Capture before the remote read. Closure never goes through label admission. */
@ApplicationScoped
class WorkTicketClosure {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;

    record Binding(WorkSourceRegistry.Source source, long policyRevision, WorkIssueRef issue,
                   String id, long revision, long generation) {}

    Binding beforeRead(WorkSourceRegistry.Source source, long policyRevision, WorkIssueRef issue) {
        if (!source.enabled() || issue.type() != source.type() || !source.origin().equals(issue.origin())
                || !source.projectId().equals(issue.projectId())) return null;
        String id = WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue);
        try (Connection c = dataSource.getConnection()) {
            return binding(c, source, policyRevision, issue, id);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static Binding binding(Connection c, WorkSourceRegistry.Source source, long policyRevision,
                                   WorkIssueRef issue, String id) throws SQLException {
        try (var ps = c.prepareStatement("SELECT revision,generation FROM work_item WHERE id=? AND source_id=?"
                + " AND repository_id=? AND issue_id=? AND NOT left_out AND " + WorkItemListQuery.LIST_STATUS + " <> 'preparing'")) {
            ps.setString(1, id);
            ps.setObject(2, source.id());
            ps.setObject(3, source.repositoryId());
            ps.setString(4, issue.issueId());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? new Binding(source, policyRevision, issue, id, rows.getLong(1), rows.getLong(2)) : null;
            }
        }
    }

    @Transactional
    public boolean reconcile(Binding seen, WorkSource.Fetch read) {
        if (seen == null || !seen.source().enabled() || !(read instanceof WorkSource.Fetch.Found found)
                || found.ticket() == null || found.ticket().state() != WorkTicket.State.CLOSED
                || found.ticket().location() == null || !seen.issue().equals(found.ticket().location().ref())) return false;
        try (Connection c = dataSource.getConnection()) {
            if (!transitions.current(c, seen.source(), seen.policyRevision())) return false;
            WorkItemTransitions.lockItem(c, seen.id());
            if (!seen.equals(binding(c, seen.source(), seen.policyRevision(), seen.issue(), seen.id()))) return false;
            var history = store.history(c, seen.id());
            if (history.isEmpty() || history.size() != seen.revision()) return false;
            var facts = WorkItemTransitions.facts(history);
            var item = facts.getLast();
            if (item.generation() != seen.generation() || !item.sourceId().equals(seen.source().id())
                    || !item.repositoryId().equals(seen.source().repositoryId()) || !item.issue().ref().equals(seen.issue()))
                return false;
            var decision = WorkItemLifecycle.ticketClosedExternally(facts);
            if (decision.isEmpty() || !idle(c, seen.id())) return false;
            store.appendDecision(c, history, decision.get(), "ticket-closed:" + seen.revision());
            return true;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Cannot record external ticket closure", failure); }
    }

    /** Until a run, publication or pull request is known safe, leave it and its decisions alone. */
    private static boolean idle(Connection c, String id) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT 1 FROM work_item w WHERE w.id=?
                  AND NOT EXISTS (SELECT 1 FROM work_phase_attempt WHERE work_item_id=w.id AND state='started')
                  AND NOT EXISTS (SELECT 1 FROM factory_run WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_run_effect WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_prepare_effect WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_verify_effect WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_delivery_effect WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_pull_request_state WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_land_effect WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_land_observation WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_review_fix WHERE work_item_id=w.id)
                  AND NOT EXISTS (SELECT 1 FROM work_restart_close WHERE work_item_id=w.id)
                """)) {
            ps.setString(1, id);
            try (var rows = ps.executeQuery()) { return rows.next(); }
        }
    }
}
