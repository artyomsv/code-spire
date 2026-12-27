package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.worksource.*;
import dev.codespire.worksource.WorkSource.ListedIssue;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Durable coordinate pages; each reconciliation and checkpoint commit in the same transaction.
 *
 * <p>The list decides what is read: a ticket itself is read only when the list shows a factory label, when the list does
 * not state its labels, or when it has an item already, so a removed label is still seen. {@link WorkScanPass} says from
 * which time the list is asked, and {@link WorkScanWaits} when the scan stops for its budget or for the forge's limit.
 */
@ApplicationScoped
public class WorkSourceScanner {
    private static final Logger LOG = Logger.getLogger(WorkSourceScanner.class);
    @Inject DataSource dataSource;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemStore store;
    @Inject WorkItemTitles titles;
    @Inject WorkTitleRecheck titleRecheck;
    @Inject WorkScanWaits waits;
    @Inject WorkIdleItems idle;
    @Inject WorkScanBatch batch;
    @Inject WorkScanRecovery recovery;
    private final WorkScanClients clients = new WorkScanClients();
    private static final int MAX_ITEMS_PER_SWEEP = 10;

    /** A person asks for a scan: the next pass lists every open ticket, not only the changed ones. */
    public void request(UUID source) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_source SET scan_requested=true,scan_full_requested_at=now() WHERE id=?")) {
            ps.setObject(1, source);
            if (ps.executeUpdate() != 1) throw new IllegalArgumentException("Source is not registered");
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    @Scheduled(every="${spire.work-scan-interval:30s}", concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void sweep() {
        List<UUID> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT s.id FROM work_source s JOIN scm_provider a ON a.id=s.account_id
                 WHERE s.enabled AND (s.scan_requested OR s.checked_at IS NULL OR s.checked_at < now()-interval '5 minutes')
                    AND (s.scan_resume_at IS NULL OR s.scan_resume_at <= now() OR s.scan_bot<>a.bot_account_id)
                ORDER BY s.checked_at NULLS FIRST,s.id LIMIT 1
                """); ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getObject(1, UUID.class)); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        ids.forEach(this::scan);
    }

    public boolean scan(UUID id) {
        WorkSourceRegistry.Source source = sources.get(id).orElseThrow();
        if (!source.enabled()) { sources.health(id, "source_unavailable"); return false; }
        if (waits.waits(source)) return false;
        // Its reads may have met the rate limit, and a stopping server ends here.
        if (titleRecheck.beforeScan(id) && (Thread.currentThread().isInterrupted() || waits.waits(source))) return false;
        long policyRevision = policies.get(source.repositoryId()).revision();
        boolean scanned = batch.next(source) == null ? scanPage(source, policyRevision) : reconcilePending(source, policyRevision);
        if (scanned) titleRecheck.afterScan(id);
        return scanned;
    }

    private boolean scanPage(WorkSourceRegistry.Source source, long policyRevision) {
        WorkScanPass pass = WorkScanPass.open(dataSource, source, policyRevision);
        clients.drop(source.id());
        if (pass.first() && pass.since() == null) idle.leaveOutAll(source.id());
        waits.spent(source.id(), 1 + clientCost(source));
        FutureTask<WorkPage<ListedIssue>> task = new FutureTask<>(() -> client(source).listedIssues(source.cursor(), pass.since()));
        Thread.ofVirtual().start(task);
        WorkPage<ListedIssue> page;
        try {
            page = awaitCandidates(task);
        } catch (Exception failure) {
            task.cancel(true);
            Throwable cause = failure instanceof ExecutionException && failure.getCause() != null ? failure.getCause() : failure;
            Instant retryAt = WorkSourceException.retryAtOf(cause);
            if (retryAt != null) return rateLimited(source, retryAt);
            clients.drop(source.id());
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
        return switch (stage(source, policyRevision, new Listed(pass, page))) {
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

    /** The page's client; it counts as a request only when it has to be built. */
    private WorkSource client(WorkSourceRegistry.Source source) { return clients.client(source, sources::client); }

    private int clientCost(WorkSourceRegistry.Source source) { return clients.holds(source) ? 0 : source.type().requestsToOpen(); }

    private boolean rateLimited(WorkSourceRegistry.Source source, Instant retryAt) {
        waits.rateLimited(source, retryAt);
        LOG.infof("Work source %s waits: the tracker's rate limit refused a read, and it answers again at %s", source.id(), retryAt);
        return false;
    }

    private boolean unavailable(UUID id, String reason) {
        sources.health(id, "scan_unavailable");
        LOG.warnf("Work source %s scan_unavailable: %s", id, reason);
        return false;
    }

    private boolean reconcilePending(WorkSourceRegistry.Source source, long policyRevision) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int count = 0; count < MAX_ITEMS_PER_SWEEP; count++) {
            WorkScanBatch.Candidate candidate = batch.next(source);
            if (candidate == null) return true;
            if (Thread.currentThread().isInterrupted()) return false;
<<<<<<< HEAD
            // A stale listing can still contain a deleted ticket. Checkpoint it without fetching it.
            WorkEvidence observation = store.retiredId(source, candidate.issue()) == null
                    ? WorkEvidence.collect(() -> sources.client(source), candidate.issue(), null) : null;
            if (observation != null && observation.failure() != null) return unavailable(source.id(), "Evidence collection failed: " + observation.failure());
            if (!commit(source, policyRevision, candidate, observation)) return false;
=======
            // Before the first one too: listing the page may have spent the last of the budget.
            if (waits.waits(source)) return true;
            int cost = clientCost(source);
            WorkEvidence observation = read(source, candidate);
            // A stopping server is not a ticket that cannot be read.
            if (Thread.currentThread().isInterrupted()) return false;
            waits.spent(source.id(), cost + observation.reading().requests());
            // The tracker refuses everyone now, so this ticket keeps its place and its tries.
            if (observation.retryAt() != null) return rateLimited(source, observation.retryAt());
            if (observation.failure() != null) {
                batch.setAside(source, candidate);
                // A stopped item's ticket may be gone for good, which says nothing about the source.
                if (!candidate.stopped()) {
                    clients.drop(source.id());
                    return unavailable(source.id(), "Evidence collection failed: " + observation.failure());
                }
            } else if (!committed(source, policyRevision, candidate, observation)) return false;
            else {
                WorkScanRecovery.Tried tried = recovery.resume(source, observation);
                waits.spent(source.id(), tried.requests());
                // The item is still stopped, so the pass after the reset reads it again.
                if (tried.retryAt() != null) return rateLimited(source, tried.retryAt());
            }
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
            // Finish at a durable candidate boundary. One bounded observation may reach this deadline.
            if (System.nanoTime() >= deadline) return true;
        }
        return true;
    }

    /**
     * One ticket, read once. A listed ticket whose audit did not answer is still recorded, and holds the pass's time, so it
     * is listed again. For the ticket of a stopped item, which no list names again, that is a failed read. An audit that is
     * too long holds nothing: another read of it ends at the same page.
     */
    private WorkEvidence read(WorkSourceRegistry.Source source, WorkScanBatch.Candidate candidate) {
        WorkEvidence observation = WorkEvidence.collect(() -> client(source), candidate.issue(), null);
        return candidate.stopped() ? observation.orReadAgain() : observation;
    }

    /** {@link #commit}; a ticket whose commit fails is set aside before the failure goes on. */
    private boolean committed(WorkSourceRegistry.Source source, long policyRevision, WorkScanBatch.Candidate candidate, WorkEvidence observation) {
        try { return commit(source, policyRevision, candidate, observation); }
        catch (RuntimeException failure) {
            try { batch.setAside(source, candidate); }
            catch (RuntimeException second) { failure.addSuppressed(second); }
            throw failure;
        }
    }

    private record Scope(WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy) {
        String id(WorkIssueLocation issue) {
            return WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue.ref());
        }
    }

    private enum Stage { STALE, ADVANCED, PENDING }

    /** One page and the pass it belongs to. */
    private record Listed(WorkScanPass pass, WorkPage<ListedIssue> page) {}

    private Stage stage(WorkSourceRegistry.Source source, long policyRevision, Listed listed) {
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
                WorkPage<ListedIssue> page = listed.page();
                var pending = toVerify(c, scope, page);
                titles.refresh(c, listedTitles(scope, page));
                if (listed.pass().first()) {
                    listed.pass().begin(c, source.id());
                    WorkScanBatch.addStopped(c, source, pending);
                }
                if (pending.isEmpty()) {
                    batch.advance(c, source.id(), page.nextCursor());
                    return Stage.ADVANCED;
                }
                batch.write(c, new WorkScanBatch.Page(source.id(), page.nextCursor(), pending));
                return Stage.PENDING;
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    private List<WorkScanBatch.Staged> toVerify(Connection c, Scope scope, WorkPage<ListedIssue> page) throws SQLException {
        var source = scope.source();
        List<WorkScanBatch.Staged> pending = new ArrayList<>();
        for (ListedIssue candidate : page.items()) {
            var issue = candidate.issue();
            var ref = issue.ref();
            if (ref.type() != source.type() || !ref.origin().equals(source.origin())
                    || !ref.projectId().equals(source.projectId())) throw new WorkSourceException("Candidate is outside the source.");
            // The list can rule a factory label out, never in: who applied one is read from the ticket's own audit.
            boolean isUnlabelled = candidate.completeLabels()
                    .map(labels -> Collections.disjoint(labels, scope.policy().mappings().keySet())).orElse(false);
            if (!isUnlabelled || idle.isKnown(c, scope.id(issue))) pending.add(new WorkScanBatch.Staged(issue, false));
        }
        return pending;
    }

    /** What the list says, so a ticket that needs no read of its own still gets its new title and labels. */
    private static Map<String, TicketTitle> listedTitles(Scope scope, WorkPage<ListedIssue> page) {
        Map<String, TicketTitle> listed = new HashMap<>();
        for (ListedIssue candidate : page.items())
            if (candidate.title() != null) listed.put(scope.id(candidate.issue()), candidate.title().labelled(candidate.labels()));
        return listed;
    }

    private boolean commit(WorkSourceRegistry.Source source, long policyRevision, WorkScanBatch.Candidate candidate, WorkEvidence evidence) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (currentPolicy(c, source, policyRevision) == null) return false;
                if (!candidate.equals(batch.next(c, source))) return false;
                String delivery = "scan-" + candidate.batch() + "-" + candidate.position();
<<<<<<< HEAD
                if (evidence != null && store.reconcile(source, policyRevision, evidence, delivery) == null) throw new IllegalStateException("Scan authority changed");
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_scan_candidate WHERE source_id=? AND batch_id=? AND position=?")) {
                    ps.setObject(1,source.id()); ps.setObject(2,candidate.batch()); ps.setInt(3,candidate.position());
                    if (ps.executeUpdate() != 1) throw new IllegalStateException("Scan checkpoint changed");
                }
                if (pending(c,source) == null) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT scan_next_cursor FROM work_source WHERE id=?")) {
                        ps.setObject(1,source.id()); try (ResultSet rs = ps.executeQuery()) { rs.next(); advance(c,source.id(),rs.getString(1)); }
                    }
                }
=======
                if (store.reconcile(source, policyRevision, evidence, delivery) == null) throw new IllegalStateException("Scan authority changed");
                // Its labels have no applier until the audit answers, so the next pass must ask again.
                if (evidence.reading().auditFailed()) WorkScanPass.incomplete(c, source.id());
                batch.done(c, source, candidate);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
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
}
