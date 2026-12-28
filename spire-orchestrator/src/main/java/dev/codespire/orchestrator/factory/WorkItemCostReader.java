package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.readmodel.SeatCost;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Display only. A page and a single item both read all generations in one ledger snapshot. */
@ApplicationScoped
public class WorkItemCostReader {
    /**
     * @param charged    a charge is stored or is due; false for a run that called no model yet, or ended before it could
     * @param generation the attempt of the item that the run belongs to; null when no attempt is linked
     * @param stepIndex  the plan step it was dispatched for, each try of the step included; null for a run of no plan step
     * @param endedAt    null while it has not ended, a finished build that waits for its delivery included
     * @param failure    why it failed or was cancelled, in the words of {@link RunFailureCause#describe}; null without a cause
     */
    public record Run(String runId, String kind, RunCost cost, RunCost listCost, boolean charged, String status, Long generation,
                      Integer stepIndex, Instant startedAt, Instant endedAt, String failure) {}

    public record Costs(long costMillicents, SeatCost seatCost, List<Run> runs) {
        public static final Costs EMPTY = new Costs(0, new SeatCost(0, 0, 0, 0, 0), List.of());
    }

    // Count calls within each run, but sum every token dimension. The outer join's placeholder
    // has no call_ref and must count neither as an API call nor as an unpriced line.
    private static final String SQL = """
            SELECT r.work_item_id, r.run_id, r.kind, r.status, r.failure_cause, r.paid_by,
                   a.generation, r.step_index, r.started_at, r.ended_at,
                   COUNT(c.id) = 0 AS absent,
                   COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by = 'SUBSCRIPTION') AS seats,
                   COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NULL) AS api,
                   COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by = 'SUBSCRIPTION'
                       AND c.list_cost_millicents IS NULL) AS unlisted,
                   COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NULL
                       AND c.cost_millicents IS NULL) AS unpriced,
                   SUM(c.list_cost_millicents) FILTER (WHERE c.paid_by = 'SUBSCRIPTION') AS listed,
                   SUM(c.cost_millicents) FILTER (WHERE c.paid_by IS NULL) AS spent,
                   COUNT(c.id) = 0 OR COUNT(c.cost_millicents) < COUNT(c.id) AS unknown
              FROM factory_run r
              LEFT JOIN work_phase_attempt a ON a.id = r.work_phase_attempt_id
              LEFT JOIN llm_charge c ON c.subject_kind = 'RUN' AND c.subject_id = r.run_id
                                     AND c.archived_at IS NULL
             WHERE r.work_item_id = ANY(?)
             GROUP BY r.work_item_id, r.run_id, a.generation
             ORDER BY r.work_item_id, r.started_at, r.run_id
            """;

    public Map<String, Costs> read(Connection connection, List<String> ids) throws SQLException {
        if (ids.isEmpty()) return Map.of();
        try (PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setArray(1, connection.createArrayOf("text", ids.toArray(String[]::new)));
            try (ResultSet rows = statement.executeQuery()) {
                return collect(rows);
            }
        }
    }

    private static Map<String, Costs> collect(ResultSet rows) throws SQLException {
        Map<String, Total> totals = new HashMap<>();
        while (rows.next()) {
            totals.computeIfAbsent(rows.getString("work_item_id"), key -> new Total()).add(rows);
        }
        Map<String, Costs> result = new HashMap<>();
        totals.forEach((id, total) -> result.put(id, total.costs()));
        return result;
    }

    // RunWorkReady charges the agent call at checkpoint handoff, before delivery finishes.
    private static boolean missingCharge(ResultSet row) throws SQLException {
        if (!row.getBoolean("absent") || RunKind.valueOf(row.getString("kind")).isReview()) return false;
        return switch (row.getString("status")) {
            case FactoryRunProjection.AWAITING_DELIVERY, FactoryRunProjection.SUCCEEDED,
                 FactoryRunProjection.PUSH_GATE_REFUSED,
                 FactoryRunProjection.DELIVERED_NOTHING, FactoryRunProjection.DELIVERED_UNFINISHED -> true;
            case FactoryRunProjection.FAILED, FactoryRunProjection.CANCELLED ->
                    RunFailureCause.of(row.getString("failure_cause")).agentMayHaveSpent();
            default -> false;
        };
    }

    private static Run run(ResultSet row, RunCost cost, RunCost listCost, boolean charged) throws SQLException {
        Timestamp ended = row.getTimestamp("ended_at");
        String cause = row.getString("failure_cause");
        return new Run(row.getString("run_id"), row.getString("kind"), cost, listCost, charged, row.getString("status"),
                row.getObject("generation", Long.class), row.getObject("step_index", Integer.class),
                row.getTimestamp("started_at").toInstant(), ended == null ? null : ended.toInstant(),
                cause == null ? null : RunFailureCause.describe(cause));
    }

    private static final class Total {
        private final List<Run> runs = new ArrayList<>();
        private int seats, api, unlisted, unpriced;
        private long listed, spent;

        void add(ResultSet row) throws SQLException {
            boolean absent = missingCharge(row);
            boolean seat = PayWith.SUBSCRIPTION.equals(row.getString("paid_by"));
            int missingSeat = absent && seat ? 1 : 0;
            int missingApi = absent && !seat ? 1 : 0;
            int seatCalls = Math.addExact(row.getInt("seats"), missingSeat);
            int missing = Math.addExact(row.getInt("unlisted"), missingSeat);
            // NULL sums contribute zero to subtotals only. The counts retain missing prices.
            long listPrice = row.getLong("listed");
            long real = row.getLong("spent");
            runs.add(run(row, row.getBoolean("unknown") ? RunCost.unknown() : RunCost.of(real),
                    RunSpendReader.listCost(seatCalls, missing, listPrice), absent || !row.getBoolean("absent")));
            seats = Math.addExact(seats, seatCalls);
            api = Math.addExact(api, Math.addExact(row.getInt("api"), missingApi));
            unlisted = Math.addExact(unlisted, missing);
            unpriced = Math.addExact(unpriced, Math.addExact(row.getInt("unpriced"), missingApi));
            listed = Math.addExact(listed, listPrice);
            spent = Math.addExact(spent, real);
        }

        Costs costs() {
            return new Costs(spent, new SeatCost(seats, api, listed, unlisted, unpriced), List.copyOf(runs));
        }
    }
}
