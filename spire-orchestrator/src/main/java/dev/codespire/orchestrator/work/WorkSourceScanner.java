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
 * Label reconciliation commits with its checkpoint. A closure can safely replay before checkpointing.
 *
 * <p>{@link WorkScanPage} selects listed tickets. {@link WorkScanBatch} adds recovery and full-pass checks.
 * {@link WorkScanWaits} decides when the scan stops for its budget or for the forge's limit.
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
    @Inject WorkTicketClosure closure;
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

    boolean rateLimited(WorkSourceRegistry.Source source, Instant retryAt) {
        waits.rateLimited(source, retryAt);
        LOG.infof("Work source %s waits: the tracker's rate limit refused a read, and it answers again at %s", source.id(), retryAt);
        return false;
    }

    boolean unavailable(UUID id, String reason) {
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
            // Before the first one too: listing the page may have spent the last of the budget.
            if (waits.waits(source)) return true;
            if (!check(new Check(source, policyRevision, candidate))) return false;
            if (System.nanoTime() >= deadline) return true;
        }
        return true;
    }

    record Check(WorkSourceRegistry.Source source, long policyRevision, WorkScanBatch.Candidate candidate) {}

    private boolean check(Check check) {
        WorkSourceRegistry.Source source = check.source();
        WorkScanBatch.Candidate candidate = check.candidate();
        if (guarded(source, candidate, () -> store.retiredId(source, candidate.issue()) != null))
            return guarded(source, candidate, () -> checkpoint(check, Checkpoint.finish(null)));
        int cost = clientCost(source);
        WorkTicketClosure.Binding binding = closure.beforeRead(source, check.policyRevision(), candidate.issue().ref());
        // A paused incremental candidate can outlive its request, even across re-admission.
        if (candidate.recheck() != null && (binding == null || !candidate.recheck().equals(binding.recheck())))
            return guarded(source, candidate, () -> checkpoint(check, Checkpoint.finish(null)));
        WorkObservation read = candidate.closureOnly() ? WorkEvidence.closureOnly(() -> client(source), candidate.issue())
                : WorkEvidence.intake(() -> client(source), candidate.issue(), null);
        if (Thread.currentThread().isInterrupted()) return false;
        waits.spent(source.id(), cost + read.reading().requests());
        if (read instanceof WorkEvidence evidence)
            return handleEvidence(check, binding, candidate.stopped() ? evidence.orReadAgain() : evidence);
        // Check proposals outside the checkpoint transaction. A replay sees the completed revision.
        return guarded(source, candidate, () -> {
            if (read instanceof WorkObservation.Closed closed) {
                boolean completed = closure.reconcile(binding, closed.fetch(), WorkTicketClosure.Origin.SCAN);
                return checkpoint(check, Checkpoint.finish(completed ? null : closed.fetch().ticket()));
            }
            closure.reopened(binding);
            return checkpoint(check, Checkpoint.finish(((WorkObservation.Current) read).fetch().ticket()));
        });
    }

    boolean handleEvidence(Check check, WorkTicketClosure.Binding binding, WorkEvidence observation) {
        WorkSourceRegistry.Source source = check.source();
        WorkScanBatch.Candidate candidate = check.candidate();
        if (observation.failure() != null) return new WorkScanFailure(check, observation).handle(this, clients);
        if (observation.state() == WorkTicket.State.OPEN) closure.reopened(binding);
        if (!guarded(source, candidate, () -> checkpoint(check, Checkpoint.ordinary(observation)))) return false;
        if (binding == null || binding.preparing() || observation.state() != WorkTicket.State.OPEN) return true;
        WorkScanRecovery.Tried tried = recovery.afterCheckpoint(binding, observation, candidate.deliveryId());
        waits.spent(source.id(), tried.requests());
        return tried.retryAt() == null || rateLimited(source, tried.retryAt());
    }

    /** A damaged history must yield its place even when it fails before the tracker read. */
    private boolean guarded(WorkSourceRegistry.Source source, WorkScanBatch.Candidate candidate,
                            java.util.function.BooleanSupplier operation) {
        try { return operation.getAsBoolean(); }
        catch (WorkScanWaits.Paused paused) { return false; }
        catch (RuntimeException failure) {
            try { batch.setAside(source, candidate); }
            catch (RuntimeException second) { failure.addSuppressed(second); }
            throw failure;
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
                WorkPage<ListedIssue> page = listed.page();
                WorkScanPage scoped = new WorkScanPage(source, policy, page);
                List<WorkIssueLocation> pending = scoped.toVerify(c, idle);
                titles.refresh(c, scoped.titles());
                if (listed.pass().first()) listed.pass().begin(c, source.id());
                if (batch.write(c, new WorkScanBatch.Page(source.id(), page.nextCursor(), pending, listed.pass()))) return Stage.PENDING;
                batch.advance(c, source.id(), page.nextCursor());
                return Stage.ADVANCED;
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    // Keep a failed skip outside guarded's ordinary retry fallback.
    boolean skip(Check check, String reason) {
        if (!checkpoint(check, Checkpoint.skip(check.candidate()))) return false;
        LOG.debugf("Work source %s skipped a scan candidate: %s", check.source().id(), reason);
        return true;
    }

    private enum Coverage { COMPLETE, INCOMPLETE }

    private record Checkpoint(WorkEvidence evidence, WorkTicket ticket, Coverage coverage) {
        static Checkpoint skip(WorkScanBatch.Candidate candidate) {
            // Unlisted stopped tickets are added again even on incremental passes.
            return new Checkpoint(null, null, candidate.stopped() ? Coverage.COMPLETE : Coverage.INCOMPLETE);
        }

        static Checkpoint ordinary(WorkEvidence evidence) {
            return new Checkpoint(evidence, null, evidence.reading().auditFailed() ? Coverage.INCOMPLETE : Coverage.COMPLETE);
        }

        static Checkpoint finish(WorkTicket ticket) { return new Checkpoint(null, ticket, Coverage.COMPLETE); }
    }

    private boolean checkpoint(Check check, Checkpoint change) {
        WorkTicket ticket = change.ticket();
        WorkEvidence evidence = change.evidence();
        WorkSourceRegistry.Source source = check.source();
        long policyRevision = check.policyRevision();
        WorkScanBatch.Candidate candidate = check.candidate();
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (currentPolicy(c, source, policyRevision) == null) return false;
                if (!candidate.equals(batch.next(c, source))) return false;
                if (ticket != null) {
                    String id = WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), candidate.issue().ref());
                    titles.refresh(c, id, ticket.observedTitle().labelled(ticket.currentLabels()));
                }
                String delivery = candidate.deliveryId();
                if (evidence != null && store.reconcile(source, policyRevision, evidence, delivery) == null) throw new IllegalStateException("Scan authority changed");
                // The next pass must cover unread tickets and unanswered audits, even on the last row.
                if (change.coverage() == Coverage.INCOMPLETE) WorkScanPass.incomplete(c, source.id());
                batch.done(c, source, candidate);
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
