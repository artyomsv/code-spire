package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.BuildDefaults;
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
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;

/** A schedule lives only for the revision that finished the failed attempt. */
@ApplicationScoped
class WorkDraftRetries {
    @Inject DataSource dataSource;
    @Inject WorkClock clock;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkPrepareReads reads;
    @Inject BuildDefaults defaults;
    @Inject EncryptionService encryption;

    static int starts(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND generation=? AND kind=?
                   AND transient_of IS NOT NULL
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, item.phase().toUpperCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    record Schedule(int ordinal, Instant now) {}

    private static Instant roundedUp(Instant at) {
        // PostgreSQL timestamps have microsecond precision. Round up to avoid an early start.
        return at.plusNanos(999).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    static void schedule(Connection c, WorkItemEvent item, Schedule schedule) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_prepare_effect e SET retry_revision=i.revision,retry_ordinal=?,retry_at=?,deferrals=0
                  FROM work_item i WHERE i.id=? AND e.work_item_id=i.id AND e.generation=i.generation
                   AND e.kind=upper(i.phase) AND e.attempt_id=? AND i.reason='draft_retry_pending'
                """)) {
            ps.setInt(1, schedule.ordinal());
            Instant at = schedule.now().plusSeconds(schedule.ordinal() == 1 ? 60 : 300);
            ps.setTimestamp(2, Timestamp.from(roundedUp(at)));
            ps.setString(3, item.workItemId());
            ps.setObject(4, item.progress().attemptId());
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Missing failed draft attempt");
        }
    }

    /** Called on every exit, including takeover, stop, a policy observation and the retry itself. */
    static void clear(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_prepare_effect SET retry_revision=NULL,retry_ordinal=NULL,retry_at=NULL
                 WHERE work_item_id=? AND retry_at IS NOT NULL
                """)) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }

    record Due(String id, UUID attempt, long revision, long generation, WorkDraftBinding.Kind kind, int ordinal, Instant at) {
        boolean matches(WorkItemEvent item, long size) {
            return revision == size && generation == item.generation() && kind.name().equalsIgnoreCase(item.phase())
                    && item.draft() != null && item.preparation() == null && item.draft().artifactFor(item.phase()) == null
                    && "awaiting_input".equals(item.workflowStatus()) && WorkDraftLifecycle.RETRY_PENDING.equals(item.reason())
                    && "DRAFT_RUN_FAILED".equals(item.milestone()) && attempt.equals(item.progress().attemptId())
                    && "completed".equals(item.progress().attemptState()) && item.phase().equals(item.progress().attemptPhase());
        }
    }

    List<Due> due(int limit) {
        List<Due> result = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT work_item_id,attempt_id,retry_revision,generation,kind,retry_ordinal,retry_at
                  FROM work_prepare_effect WHERE retry_at<=? ORDER BY retry_at,attempt_id LIMIT ?
                """)) {
            ps.setTimestamp(1, Timestamp.from(clock.now()));
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(new Due(rs.getString(1), rs.getObject(2, UUID.class), rs.getLong(3),
                        rs.getLong(4), WorkDraftBinding.Kind.valueOf(rs.getString(5)), rs.getInt(6), rs.getTimestamp(7).toInstant()));
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return result;
    }

    private record Inputs(Due due, WorkItemTransitions.Observation observed, WorkPrepareReads.Reads remote) {}

    private Inputs observe(Due due) {
        List<EventEnvelope> snapshot = store.history(due.id());
        WorkItemEvent before = (WorkItemEvent) snapshot.getLast().payload();
        if (!due.matches(before, snapshot.size())) return null;
        WorkItemTransitions.Observation observed = transitions.observe(before.sourceId(), before.issue());
        WorkPrepareReads.Reads remote = reads.read(before, observed);
        return new Inputs(due, observed, remote);
    }

    /** Remote reads precede the lock. A competing sweep can win while those reads are in flight. */
    void start(Due due) {
        if (clock.now().isBefore(due.at())) return;
        Inputs inputs = observe(due);
        transitions.underLock(due.id(), (c, history, item) -> {
            Instant now = clock.now();
            if (now.isBefore(due.at())) return null;
            int deferrals = lockedDeferrals(c, due);
            if (deferrals < 0) return null;
            boolean current = inputs != null && due.matches(item, history.size()) && starts(c, item) + 1 == due.ordinal()
                    && authorityCurrent(c, item, inputs);
            if (current && inputs.remote().deferral() != null
                    && defer(c, inputs, new Backoff(deferrals, now))) return null;
            if (!current || !eligible(c, item, inputs)) {
                if (WorkDraftLifecycle.RETRY_PENDING.equals(item.reason()))
                    store.appendDecision(c, history, WorkDraftLifecycle.cancelWait(item).withMilestone("DRAFT_RETRY_CANCELLED"),
                            "draft-cancel:" + due.attempt());
                else clear(c, due.id());
                return null;
            }
            WorkItemEvent next = transitions.enterPrepared(c, history, item, false, now,
                    WorkItemLifecycle.EntryMode.DRAFT, WorkArtifacts.Evidence.absent());
            transitions.decide(c, new WorkItemTransitions.Decision(history, next, "draft-transient:" + due.attempt()));
            if ("PHASE_STARTED".equals(next.milestone())) link(c, due.attempt(), next.progress().attemptId());
            return null;
        });
    }

    private static int lockedDeferrals(Connection c, Due due) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT deferrals FROM work_prepare_effect WHERE work_item_id=? AND attempt_id=? AND retry_revision=?
                   AND generation=? AND kind=? AND retry_ordinal=? AND retry_at=? FOR UPDATE
                """)) {
            ps.setString(1, due.id());
            ps.setObject(2, due.attempt());
            ps.setLong(3, due.revision());
            ps.setLong(4, due.generation());
            ps.setString(5, due.kind().name());
            ps.setInt(6, due.ordinal());
            ps.setTimestamp(7, Timestamp.from(due.at()));
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : -1; }
        }
    }

    private record Backoff(int previous, Instant now) {
        Instant next(Instant reset) {
            return reset == null ? now.plusSeconds(30L << previous) : WorkRateWait.bounded(reset, now);
        }
    }

    /** The locked schedule still belongs to this sweep. A fifth unanswered read ends the wait. */
    private static boolean defer(Connection c, Inputs inputs, Backoff backoff) throws SQLException {
        WorkPrepareReads.Deferral failure = inputs.remote().deferral();
        boolean retry = backoff.previous() < 4;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_prepare_effect SET reason=?,deferrals=deferrals+1,retry_at=?,updated_at=now()
                 WHERE attempt_id=?
                """)) {
            ps.setString(1, failure.reason());
            Instant at = retry ? roundedUp(backoff.next(failure.retryAt())) : inputs.due().at();
            ps.setTimestamp(2, Timestamp.from(at));
            ps.setObject(3, inputs.due().attempt());
            ps.executeUpdate();
        }
        return retry;
    }

    private boolean authorityCurrent(Connection c, WorkItemEvent item, Inputs inputs) throws SQLException {
        WorkItemTransitions.Observation observed = inputs.observed();
        return transitions.current(c, observed) && observed.source().enabled()
                && WorkItemTransitions.authority(observed.source()).equals(item.authority())
                && observed.policy().revision() == item.policyRevision();
    }

    private boolean eligible(Connection c, WorkItemEvent item, Inputs inputs) throws SQLException {
        WorkItemTransitions.Observation observed = inputs.observed();
        WorkPrepareReads.Reads remote = inputs.remote();
        Due due = inputs.due();
        if (remote.refusal() != null || remote.deferral() != null || !transitions.select(observed, item).equals(item.policy())
                || !WorkEvidence.digest(remote.ticket()).equals(observed.evidence().ticketDigest())) return false;
        long setup = remote.setup().revision();
        if (defaults.get(c, item.repositoryId(), true).revision() != setup
                || due.kind() == WorkDraftBinding.Kind.PLAN && item.draft().setupRevision() != setup) return false;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_prepare_effect e JOIN work_phase_attempt a ON a.id=e.attempt_id
                  JOIN work_item i ON i.id=e.work_item_id AND i.generation=e.generation AND i.revision=e.retry_revision
                 WHERE e.attempt_id=? AND e.state='done' AND e.result_processed AND e.failure_transient
                   AND a.work_item_id=e.work_item_id AND a.generation=e.generation AND upper(a.phase)=e.kind
                   AND NOT i.left_out AND i.phase=a.phase AND i.preparation_mode='generated'
                   AND i.workflow_status='awaiting_input' AND i.reason='draft_retry_pending'
                   AND a.state='completed' AND e.setup_revision=? AND e.provisional_digest=?
                """)) {
            ps.setObject(1, due.attempt());
            ps.setLong(2, setup);
            ps.setString(3, WorkPrepareReads.provisionalDigest(setup, remote.ticket(), due.kind()));
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Projection created the pending effect. Rebind encrypted prompt fields to its new identity. */
    private void link(Connection c, UUID from, UUID to) throws SQLException {
        try (PreparedStatement read = c.prepareStatement("SELECT note,validation_error FROM work_prepare_effect WHERE attempt_id=?");
             PreparedStatement write = c.prepareStatement("""
                     UPDATE work_prepare_effect SET transient_of=?,note=?,validation_error=? WHERE attempt_id=? AND state='pending'
                     """)) {
            read.setObject(1, from);
            try (ResultSet rs = read.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("Missing draft predecessor");
                write.setObject(1, from);
                write.setBytes(2, rebind(rs.getBytes(1), WorkPrepareReads.noteAad(from), WorkPrepareReads.noteAad(to)));
                write.setBytes(3, rebind(rs.getBytes(2), WorkPrepareReads.errorAad(from), WorkPrepareReads.errorAad(to)));
                write.setObject(4, to);
                if (write.executeUpdate() != 1) throw new IllegalStateException("Missing draft retry");
            }
        }
    }

    private byte[] rebind(byte[] value, String from, String to) {
        return value == null ? null : encryption.encrypt(encryption.decrypt(value, from), to);
    }
}
