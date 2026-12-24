package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.worksource.*;
import dev.codespire.worksource.WorkSource.ListedIssue;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** Durable coordinate pages; each reconciliation and checkpoint commit in the same transaction. */
@ApplicationScoped
public class WorkSourceScanner {
    private static final Logger LOG = Logger.getLogger(WorkSourceScanner.class);
    @Inject DataSource dataSource;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemStore store;
    @Inject WorkItemTitles titles;
    @Inject WorkTitleRecheck titleRecheck;
    private record Candidate(UUID batch, int position, WorkIssueLocation issue) {}
    private static final int MAX_ITEMS_PER_SWEEP = 10;

    public void request(UUID source) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_source SET scan_requested=true WHERE id=?")) {
            ps.setObject(1, source);
            if (ps.executeUpdate() != 1) throw new IllegalArgumentException("Source is not registered");
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    @Scheduled(every="${spire.work-scan-interval:30s}", concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void sweep() {
        List<UUID> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT id FROM work_source WHERE enabled AND (scan_requested OR checked_at IS NULL OR checked_at < now()-interval '5 minutes')
                ORDER BY checked_at NULLS FIRST,id LIMIT 1
                """); ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getObject(1, UUID.class)); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        ids.forEach(this::scan);
    }

    public boolean scan(UUID id) {
        WorkSourceRegistry.Source source = sources.get(id).orElseThrow();
        if (!source.enabled()) { sources.health(id, "source_unavailable"); return false; }
        long policyRevision = policies.get(source.repositoryId()).revision();
        boolean scanned = pending(source) == null ? scanPage(source, policyRevision) : reconcilePending(source, policyRevision);
        if (scanned) titleRecheck.afterScan(id);
        return scanned;
    }

    private boolean scanPage(WorkSourceRegistry.Source source, long policyRevision) {
        FutureTask<WorkPage<ListedIssue>> task = new FutureTask<>(() -> sources.client(source).listedIssues(source.cursor()));
        Thread.ofVirtual().start(task);
        WorkPage<ListedIssue> page;
        try {
            page = awaitCandidates(task);
        } catch (Exception failure) {
            task.cancel(true);
            Throwable cause = failure instanceof ExecutionException && failure.getCause() != null ? failure.getCause() : failure;
            String reason = candidateFailure(cause);
            sources.health(source.id(), "scan_unavailable");
            if (reason == null) {
                // Unexpected: keep the stack frames, never the message, cause or suppressed text (it may quote the forge).
                LOG.warnf(new UnexpectedCandidateFailure(cause), "Work source %s scan_unavailable: %s", source.id(), UNKNOWN_FAILURE);
            } else {
                LOG.warnf("Work source %s scan_unavailable: %s", source.id(), reason);
            }
            // Restore the interrupt last, so recording the health is not refused by an interrupted thread.
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
        if (page.items().size() > 100) return unavailable(source.id(), "Candidate page exceeds 100 items");
        if (page.nextCursor() != null && page.nextCursor().equals(source.cursor()))
            return unavailable(source.id(), "Candidate page repeated the current cursor");
        return switch (stage(source, policyRevision, page)) {
            case STALE -> false;
            case ADVANCED -> true;
            case PENDING -> reconcilePending(source, policyRevision);
        };
    }

    WorkPage<ListedIssue> awaitCandidates(Future<WorkPage<ListedIssue>> task)
            throws InterruptedException, ExecutionException, TimeoutException {
        return task.get(20, TimeUnit.SECONDS);
    }

    static final String UNKNOWN_FAILURE = "Candidate retrieval failed for an unknown reason";

    /** A safe reason, or null when the failure is unexpected and only its stack frames may be logged. */
    private static String candidateFailure(Throwable cause) {
        if (cause instanceof TimeoutException) return "Candidate retrieval timed out";
        if (cause instanceof InterruptedException) return "Candidate retrieval interrupted";
        if (cause instanceof WorkSourceException safe && safe.getMessage() != null && !safe.getMessage().isBlank())
            return "Candidate retrieval failed: " + safe.getMessage();
        return null;
    }

    /** The original stack frames under a fixed message: no remote text, no cause, no suppressed exceptions. */
    static final class UnexpectedCandidateFailure extends RuntimeException {
        UnexpectedCandidateFailure(Throwable original) {
            super("Unexpected " + original.getClass().getName() + " while reading candidates", null, false, true);
            setStackTrace(original.getStackTrace());
        }
    }

    private boolean unavailable(UUID id, String reason) {
        sources.health(id, "scan_unavailable");
        LOG.warnf("Work source %s scan_unavailable: %s", id, reason);
        return false;
    }

    private boolean reconcilePending(WorkSourceRegistry.Source source, long policyRevision) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int count = 0; count < MAX_ITEMS_PER_SWEEP; count++) {
            Candidate candidate = pending(source);
            if (candidate == null) return true;
            if (Thread.currentThread().isInterrupted()) return false;
            WorkEvidence observation = WorkEvidence.collect(() -> sources.client(source), candidate.issue(), null);
            if (observation.failure() != null) return unavailable(source.id(), "Evidence collection failed: " + observation.failure());
            if (!commit(source, policyRevision, candidate, observation)) return false;
            // Finish at a durable candidate boundary. One bounded observation may reach this deadline.
            if (System.nanoTime() >= deadline) return true;
        }
        return true;
    }

    private record Scope(WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy) {
        String id(WorkIssueLocation issue) {
            return WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue.ref());
        }
    }

    private enum Stage { STALE, ADVANCED, PENDING }

    private Stage stage(WorkSourceRegistry.Source source, long policyRevision, WorkPage<ListedIssue> page) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                var policy = currentPolicy(c, source, policyRevision);
                if (policy == null) return Stage.STALE;
                try (PreparedStatement ps = c.prepareStatement("SELECT scan_batch FROM work_source WHERE id=?")) {
                    ps.setObject(1, source.id()); try (ResultSet rs = ps.executeQuery()) {
                        rs.next(); if (rs.getObject(1) != null) return Stage.STALE;
                    }
                }
                Scope scope = new Scope(source, policy);
                List<WorkIssueLocation> pending = toVerify(c, scope, page);
                titles.refresh(c, listedTitles(scope, page));
                if (pending.isEmpty()) {
                    advance(c, source.id(), page.nextCursor());
                    return Stage.ADVANCED;
                }
                writeBatch(c, new Batch(source.id(), page.nextCursor()), pending);
                return Stage.PENDING;
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    private List<WorkIssueLocation> toVerify(Connection c, Scope scope, WorkPage<ListedIssue> page) throws SQLException {
        var source = scope.source();
        List<WorkIssueLocation> pending = new ArrayList<>();
        for (ListedIssue candidate : page.items()) {
            var issue = candidate.issue();
            var ref = issue.ref();
            if (ref.type() != source.type() || !ref.origin().equals(source.origin())
                    || !ref.projectId().equals(source.projectId())) throw new WorkSourceException("Candidate is outside the source.");
            if (!unchangedIdle(c, scope, candidate)) pending.add(issue);
        }
        return pending;
    }

    /** What the list says, so a ticket that needs no read of its own still gets its new title. */
    private static Map<String, TicketTitle> listedTitles(Scope scope, WorkPage<ListedIssue> page) {
        Map<String, TicketTitle> listed = new HashMap<>();
        for (ListedIssue candidate : page.items())
            if (candidate.title() != null) listed.put(scope.id(candidate.issue()), candidate.title());
        return listed;
    }

    private record Batch(UUID sourceId, String nextCursor) {}

    private static void writeBatch(Connection c, Batch page, List<WorkIssueLocation> pending) throws SQLException {
        UUID sourceId = page.sourceId();
        String nextCursor = page.nextCursor();
        UUID batch = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_batch=?,scan_next_cursor=?,scan_requested=true WHERE id=?")) {
            ps.setObject(1,batch); ps.setString(2,nextCursor); ps.setObject(3,sourceId); ps.executeUpdate();
        }
        int position = 0;
        for (WorkIssueLocation issue : pending) {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_scan_candidate(source_id,batch_id,position,issue_id,issue_key,tracker_url) VALUES (?,?,?,?,?,?)")) {
                ps.setObject(1,sourceId); ps.setObject(2,batch); ps.setInt(3,position++); ps.setString(4,issue.ref().issueId());
                ps.setString(5,issue.issueKey()); ps.setString(6,issue.link().toString()); ps.executeUpdate();
            }
        }
    }

    private static boolean matchesIdleProjection(Connection c, Scope scope, WorkIssueLocation issue) throws SQLException {
        var source = scope.source();
        try (var ps = c.prepareStatement("""
                SELECT 1 FROM work_item w WHERE w.id=? AND w.source_id=? AND w.repository_id=?
                    AND w.issue_id=? AND w.issue_key=? AND w.tracker_url=? AND w.profile_id IS NULL
                    AND w.policy_revision=? AND w.workflow_status='not_eligible' AND NOT
                """ + WorkActivityPoller.NEEDS_ACTIVITY)) {
            ps.setString(1, scope.id(issue));
            ps.setObject(2, source.id());
            ps.setObject(3, source.repositoryId());
            ps.setString(4, issue.ref().issueId());
            ps.setString(5, issue.issueKey());
            ps.setString(6, issue.link().toString());
            ps.setLong(7, scope.policy().revision());
            try (var rows = ps.executeQuery()) { return rows.next(); }
        }
    }

    // Only a negative list result is useful. A mapped name can have a new applier on every scan.
    private boolean unchangedIdle(Connection c, Scope scope, ListedIssue candidate) throws SQLException {
        var policy = scope.policy();
        if (!candidate.completeLabels().map(labels -> Collections.disjoint(labels, policy.mappings().keySet()))
                .orElse(false)) return false;
        var issue = candidate.issue();
        if (!matchesIdleProjection(c, scope, issue)) return false;
        var source = scope.source();
        String id = scope.id(issue);
        WorkItemEvent item;
        try {
            item = store.latest(id);
        } catch (RuntimeException unreadable) {
            // Reconciliation reads the stream again after earlier candidates have committed.
            return false;
        }
        if (item == null) return false;
        // Require the entire decision to match a never-admitted item under today's authority.
        // This also rules out ignored labels, earlier admissions, gates and execution progress.
        var empty = WorkPolicy.select(List.of(), source.allowedActors(), policy.mappings(), policy.ceiling(), null);
        var idle = WorkItemLifecycle.reconcile(id, source.id(), source.repositoryId(), issue, policy.revision(),
                WorkItemTransitions.authority(source), empty, null);
        if (item.control() != null) {
            // Registration pins the tracker bot even on an idle item.
            idle = idle.controlled(new WorkControl(null, null, null, null, null, null, null, null, item.control().trackerActor()));
        }
        return idle.equals(item);
    }

    private boolean commit(WorkSourceRegistry.Source source, long policyRevision, Candidate candidate, WorkEvidence evidence) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (currentPolicy(c, source, policyRevision) == null) return false;
                Candidate current = pending(c, source);
                if (!candidate.equals(current)) return false;
                String delivery = "scan-" + candidate.batch() + "-" + candidate.position();
                if (store.reconcile(source, policyRevision, evidence, delivery) == null) throw new IllegalStateException("Scan authority changed");
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_scan_candidate WHERE source_id=? AND batch_id=? AND position=?")) {
                    ps.setObject(1,source.id()); ps.setObject(2,candidate.batch()); ps.setInt(3,candidate.position());
                    if (ps.executeUpdate() != 1) throw new IllegalStateException("Scan checkpoint changed");
                }
                if (pending(c,source) == null) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT scan_next_cursor FROM work_source WHERE id=?")) {
                        ps.setObject(1,source.id()); try (ResultSet rs = ps.executeQuery()) { rs.next(); advance(c,source.id(),rs.getString(1)); }
                    }
                }
                return true;
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }
    private WorkPolicyRegistry.Policy currentPolicy(Connection c, WorkSourceRegistry.Source source, long revision) throws SQLException {
        WorkSourceRegistry.Source current = sources.get(c, source.id(), true).orElseThrow();
        if (!current.enabled() || !source.version().equals(current.version()) || !Objects.equals(source.cursor(), current.cursor())
                || !source.accountId().equals(current.accountId()) || !source.allowedActors().equals(current.allowedActors())) return null;
        var policy = policies.get(c, source.repositoryId(), true);
        return policy.revision() == revision ? policy : null;
    }
    private Candidate pending(WorkSourceRegistry.Source source) {
        try (Connection c = dataSource.getConnection()) { return pending(c,source); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
    private Candidate pending(Connection c, WorkSourceRegistry.Source source) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT batch_id,position,issue_id,issue_key,tracker_url FROM work_scan_candidate WHERE source_id=? ORDER BY position LIMIT 1")) {
            ps.setObject(1,source.id()); try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Candidate(rs.getObject(1,UUID.class),rs.getInt(2),new WorkIssueLocation(
                        new WorkIssueRef(source.type(),source.origin(),source.projectId(),rs.getString(3)),rs.getString(4),java.net.URI.create(rs.getString(5))));
            }
        }
    }
    private void advance(Connection c, UUID source, String next) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_cursor=?,scan_requested=?,scan_batch=NULL,scan_next_cursor=NULL,health='healthy',checked_at=now() WHERE id=?")) {
            ps.setString(1,next); ps.setBoolean(2,next != null); ps.setObject(3,source); ps.executeUpdate();
        }
    }
}
