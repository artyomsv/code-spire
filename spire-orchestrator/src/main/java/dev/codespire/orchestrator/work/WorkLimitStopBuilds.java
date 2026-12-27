package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitStop;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Whether the finished build that an item stopped at a limit goes on from is still there (artyomsv/code-spire#755). At
 * verify and deliver it is the build itself, until the stop's deadline. At build it is the checkpoint of an earlier plan
 * step: the run worker keeps that longer and tells nobody when it removes it, so only a deleted build store is known here.
 */
@ApplicationScoped
class WorkLimitStopBuilds {
    /** The phases that need the finished build itself; an earlier phase can start from its checkpoint or make another. */
    private static final Set<String> NEEDS_BUILD = Set.of("verify", "deliver");

    @Inject WorkClock clock;
    @Inject WorkStepAssembly steps;

    /** Until when the stop's build is kept at the latest; null when what goes on needs no finished build, or no time is known. */
    static Instant keptUntil(WorkLimitStop stop, List<EventEnvelope> history) {
        return needsBuild(stop, last(history)) ? WorkLimitStopExpiry.keptUntil(history) : null;
    }

    /** Asked in the preview, and again under the item lock before anything is recorded. */
    boolean ended(Connection c, WorkLimitStop stop, List<EventEnvelope> history) throws SQLException {
        WorkItemEvent item = last(history);
        if (needsBuild(stop, item)) return isPast(WorkLimitStopExpiry.keptUntil(history)) || isHeld(c, item.progress().execution());
        return stop.kind() == WorkLimitStop.Kind.PHASE && "build".equals(item.phase()) && WorkStepAssembly.buildsStep(item)
                && isStartDeleted(c, item);
    }

    private static boolean needsBuild(WorkLimitStop stop, WorkItemEvent item) {
        return stop.kind() == WorkLimitStop.Kind.PHASE && NEEDS_BUILD.contains(item.phase());
    }

    /** The sweep that writes the hold runs once a minute, so the deadline itself is compared too. */
    private boolean isPast(Instant keptUntil) {
        return keptUntil != null && !clock.now().isBefore(keptUntil);
    }

    private static boolean isHeld(Connection c, WorkExecution execution) throws SQLException {
        if (execution == null) return false;
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_run_hold_outbox WHERE run_id=?")) {
            ps.setString(1, execution.runId());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /**
     * Whether the store that has the checkpoint the next step must start from was deleted. The row of the store is held to
     * the end of the transaction: a delete waits, and then sees an item that goes on and needs the store.
     */
    private boolean isStartDeleted(Connection c, WorkItemEvent item) throws SQLException {
        Optional<String> run = steps.start(c, item).filter(WorkStepAssembly.Start::required).map(WorkStepAssembly.Start::fromRunId);
        if (run.isEmpty()) return false;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT s.deleted_at FROM factory_run r JOIN build_store s ON s.id=r.held_store_id WHERE r.run_id=? FOR SHARE OF s
                """)) {
            ps.setString(1, run.orElseThrow());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getTimestamp(1) != null; }
        }
    }

    private static WorkItemEvent last(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }
}
