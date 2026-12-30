package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkItemEvent;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Dispatch identity and lineage come from the effect. The aggregate records the order and
 * distinguishes a written artifact from a failed or invalid result, even before V210. */
public final class WorkDraftHistory {
    private final WorkItemEvent item;
    private final int revision;
    private final boolean preparing;
    private final Map<UUID, Long> order = new HashMap<>();
    private final Map<UUID, String> outcomes = new HashMap<>();
    private final Map<String, List<Attempt>> groups = new HashMap<>();
    private WorkDraftRetries.Due schedule;

    private WorkDraftHistory(WorkItemEvent item, int revision, boolean preparing) {
        this.item = item;
        this.revision = revision;
        this.preparing = preparing;
    }

    public record Phase(String phase, List<Attempt> attempts, int used, int limit, Instant earliestStart) {}
    public record Attempt(UUID attemptId, String runId, String origin, String outcome, String cause) {}

    static List<Phase> read(Connection c, List<EventEnvelope> events, boolean preparing) throws SQLException {
        WorkItemEvent item = (WorkItemEvent) events.getLast().payload();
        if (item.draft() == null) return null;
        WorkDraftHistory history = new WorkDraftHistory(item, events.size(), preparing);
        history.fold(events);
        history.load(c);
        return history.phases();
    }

    private void fold(List<EventEnvelope> events) {
        for (EventEnvelope envelope : events) {
            WorkItemEvent event = (WorkItemEvent) envelope.payload();
            if (event.generation() != item.generation() || event.progress() == null) continue;
            UUID id = event.progress().attemptId();
            if (id == null) continue;
            order.putIfAbsent(id, envelope.sequence());
            switch (event.milestone()) {
                case "DRAFT_RUN_FAILED" -> outcomes.put(id, "failed");
                case "DRAFT_ARTIFACT_WRITTEN" -> outcomes.put(id, "succeeded");
                case "DRAFT_INVALID", "DRAFT_ARTIFACT_REFUSED" -> outcomes.put(id, "invalid");
                case null, default -> { }
            }
        }
    }

    private void load(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT attempt_id,kind,run_id,state,transient_of,retry_of,failure_cause,
                       retry_revision,retry_at,retry_ordinal,failure_transient,result_processed
                  FROM work_prepare_effect WHERE work_item_id=? AND generation=?
                 ORDER BY created_at,attempt_id
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            try (ResultSet rs = ps.executeQuery()) {
                collect(rs);
            }
        }
    }

    private void collect(ResultSet rs) throws SQLException {
        while (rs.next()) {
            String kind = rs.getString("kind");
            Attempt attempt = attempt(rs);
            groups.computeIfAbsent(kind, ignored -> new ArrayList<>()).add(attempt);
            if (preparing && rs.getTimestamp("retry_at") != null && "done".equals(rs.getString("state"))
                    && "failed".equals(attempt.outcome()) && rs.getBoolean("result_processed") && rs.getBoolean("failure_transient")) {
                schedule = new WorkDraftRetries.Due(item.workItemId(), attempt.attemptId(), rs.getLong("retry_revision"),
                        item.generation(), WorkDraftBinding.Kind.valueOf(kind), rs.getInt("retry_ordinal"),
                        rs.getTimestamp("retry_at").toInstant());
            }
        }
    }

    private Attempt attempt(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("attempt_id", UUID.class);
        String origin = rs.getObject("transient_of") != null ? "transient"
                : rs.getObject("retry_of") != null ? "validation" : "original";
        String cause = rs.getString("failure_cause");
        String outcome = outcomes.get(id);
        if (outcome == null) outcome = dispatchOutcome(rs.getString("state"), id, cause);
        return new Attempt(id, rs.getString("run_id"), origin, outcome, cause == null ? null : RunFailureCause.of(cause).name());
    }

    private List<Phase> phases() {
        List<Phase> phases = new ArrayList<>();
        for (String kind : List.of("SPEC", "PLAN")) {
            List<Attempt> attempts = groups.get(kind);
            if (attempts == null) continue;
            attempts.sort(Comparator.comparingLong(a -> order.getOrDefault(a.attemptId(), Long.MAX_VALUE)));
            int used = (int) attempts.stream().filter(a -> "transient".equals(a.origin())).count();
            phases.add(new Phase(kind.toLowerCase(Locale.ROOT), attempts, used, WorkDraftLifecycle.MAX_TRANSIENT_RETRIES,
                    earliestStart(attempts.getLast(), used)));
        }
        return phases.isEmpty() ? null : phases;
    }

    private Instant earliestStart(Attempt last, int used) {
        return schedule != null && schedule.matches(item, revision)
                && schedule.attempt().equals(last.attemptId()) && schedule.ordinal() == used + 1 ? schedule.at() : null;
    }

    private String dispatchOutcome(String state, UUID id, String cause) {
        if ("refused".equals(state)) return "refused";
        if (cause != null) return "failed";
        if ("done".equals(state)) return "completed";
        if (!id.equals(item.progress().attemptId()) || !"active".equals(item.workflowStatus())) return "cancelled";
        return switch (state) {
            case "pending" -> "queued";
            case "sent" -> "running";
            default -> "uncertain";
        };
    }
}
