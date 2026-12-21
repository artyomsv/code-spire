package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.readmodel.SeatCost;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** Display only. A page and a single item both read all generations in one ledger snapshot. */
@ApplicationScoped
public class WorkItemCostReader {
    @Inject DataSource dataSource;

    public record Run(String runId, String kind, RunCost cost, RunCost listCost) {}
    public record Costs(long costMillicents, SeatCost seatCost, List<Run> runs) {
        public static final Costs EMPTY = new Costs(0, new SeatCost(0, 0, 0, 0, 0), List.of());
    }

    // Count calls within each run, but sum every token dimension. The outer join's placeholder
    // has no call_ref and must count neither as an API call nor as an unpriced line.
    private static final String SQL = """
            SELECT r.work_item_id, r.run_id, r.kind,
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
              LEFT JOIN llm_charge c ON c.subject_kind = 'RUN' AND c.subject_id = r.run_id
                                     AND c.archived_at IS NULL
             WHERE r.work_item_id = ANY(?)
             GROUP BY r.work_item_id, r.run_id
             ORDER BY r.work_item_id, r.started_at, r.run_id
            """;

    public Map<String, Costs> read(List<String> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<String, Total> totals = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setArray(1, connection.createArrayOf("text", ids.toArray(String[]::new)));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) totals.computeIfAbsent(rows.getString("work_item_id"), key -> new Total()).add(rows);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read work-item costs", failure);
        }
        Map<String, Costs> result = new HashMap<>();
        totals.forEach((id, total) -> result.put(id, total.costs()));
        return result;
    }

    private static final class Total {
        private final List<Run> runs = new ArrayList<>();
        private int seats, api, unlisted, unpriced;
        private long listed, spent;

        void add(ResultSet row) throws SQLException {
            int seatCalls = row.getInt("seats");
            int missing = row.getInt("unlisted");
            // NULL sums contribute zero to subtotals only. The counts retain missing prices.
            long listPrice = row.getLong("listed");
            long real = row.getLong("spent");
            runs.add(new Run(row.getString("run_id"), row.getString("kind"),
                    row.getBoolean("unknown") ? RunCost.unknown() : RunCost.of(real),
                    RunSpendReader.listCost(seatCalls, missing, listPrice)));
            seats = Math.addExact(seats, seatCalls);
            api = Math.addExact(api, row.getInt("api"));
            unlisted = Math.addExact(unlisted, missing);
            unpriced = Math.addExact(unpriced, row.getInt("unpriced"));
            listed = Math.addExact(listed, listPrice);
            spent = Math.addExact(spent, real);
        }

        Costs costs() {
            return new Costs(spent, new SeatCost(seats, api, listed, unlisted, unpriced), List.copyOf(runs));
        }
    }
}
