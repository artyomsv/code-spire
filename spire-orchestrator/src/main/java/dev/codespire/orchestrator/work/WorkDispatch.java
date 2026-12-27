package dev.codespire.orchestrator.work;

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

/**
 * A prepared command is still revocable. Consume its send permission once under the same lock as Stop.
 * After that commit the call is in flight, even if the sender dies before receiving an answer. Never
 * hold the item lock across a broker or forge call.
 */
@ApplicationScoped
class WorkDispatch {
    enum Kind {
        BUILD("work_run_effect", "uncertain"),
        DRAFT("work_prepare_effect", "uncertain"),
        VERIFY("work_verify_effect", "uncertain"),
        PUSH("work_delivery_effect", "publishing"),
        PROPOSE("work_delivery_effect", "proposing"),
        MERGE("work_land_effect", "uncertain");

        final String table;
        final String state;
        Kind(String table, String state) { this.table = table; this.state = state; }

        boolean matches(String phase) {
            return switch (this) {
                case BUILD -> "build".equals(phase);
                case DRAFT -> "spec".equals(phase) || "plan".equals(phase);
                case VERIFY -> "verify".equals(phase);
                case PUSH, PROPOSE -> "deliver".equals(phase);
                case MERGE -> "land".equals(phase);
            };
        }

        String update() {
            return "UPDATE " + table + " SET state=?,reason=? WHERE "
                    + (this == MERGE ? "effect_id" : "attempt_id") + "=? AND work_item_id=? AND generation=? AND state=?";
        }
    }

    record Coordinates(Kind kind, String id, long generation, UUID attempt, UUID token) {
        Coordinates(Kind kind, String id, long generation, UUID attempt) {
            this(kind, id, generation, attempt, null);
        }
    }

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;

    /** Bind permission to this queue turn before its slot reservation commits. */
    static UUID stage(Connection c, Kind kind, UUID attempt) throws SQLException {
        UUID token = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + kind.table
                + " SET send_claim=?,reason='awaiting_send' WHERE attempt_id=? AND state='uncertain'")) {
            ps.setObject(1, token);
            ps.setObject(2, attempt);
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Missing dispatch claim");
        }
        return token;
    }

    /** A crash before authorization leaves proof that neither external write was sent. */
    void recoverDelivery() {
        reset("""
                UPDATE work_delivery_effect SET state=CASE state WHEN 'publishing' THEN 'pending' ELSE 'pushed' END,reason=wait_reason,wait_reason=NULL
                WHERE state IN ('publishing','proposing') AND reason='awaiting_send'
                """);
    }

    void recoverMerge() {
        reset("""
                UPDATE work_land_effect SET state='checking',reason=NULL,updated_at=now()
                WHERE state='uncertain' AND reason='awaiting_send'
                """);
    }

    private void reset(String sql) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** A broker miss proved by dispatch resolution is subject to the same lock as a direct miss. */
    void recoverResolved(Kind kind) {
        recoverUnsent(kind);
        List<Coordinates> resolved = new ArrayList<>();
        String sql = "SELECT work_item_id,generation,attempt_id FROM " + kind.table + " WHERE state='uncertain' AND "
                + NEVER_RAN + " ORDER BY created_at LIMIT 20";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) resolved.add(new Coordinates(kind, rs.getString(1), rs.getLong(2), rs.getObject(3, UUID.class)));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        for (Coordinates row : resolved) change(row, Action.RESOLVED);
    }

    private static final String NEVER_RAN = """
            result_payload IS NULL AND run_id IN
            (SELECT run_id FROM factory_run WHERE status='failed' AND failure_cause='DISPATCH_FAILED')
            """;
    /** Only the exact, still unconsumed claim read by this sweep can be withdrawn. */
    void recoverUnsent(Kind kind) {
        List<Coordinates> pending = new ArrayList<>();
        String sql = "SELECT work_item_id,generation,attempt_id,send_claim FROM " + kind.table
                + " WHERE state='uncertain' AND reason='awaiting_send' ORDER BY created_at LIMIT 20";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) pending.add(new Coordinates(kind, rs.getString(1), rs.getLong(2),
                    rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        for (Coordinates row : pending) change(row, Action.RECOVER);
    }

    private enum Action { AUTHORIZE, MISSED, RESOLVED, RECOVER }

    boolean authorize(Coordinates send) {
        return change(send, Action.AUTHORIZE);
    }

    void missed(Coordinates send) {
        change(send, Action.MISSED);
    }

    private boolean change(Coordinates send, Action action) {
        Kind kind = send.kind();
        String id = send.id();
        long generation = send.generation();
        UUID attempt = send.attempt();
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                WorkItemEvent item = (WorkItemEvent) store.history(id).getLast().payload();
                boolean current = generation == item.generation() && "active".equals(item.workflowStatus())
                        && kind.matches(item.phase()) && attempt.equals(item.progress().attemptId());
                String update = kind.update();
                if (kind == Kind.PUSH && action == Action.AUTHORIZE && current)
                    update = update.replace("reason=?", "reason=COALESCE(wait_reason,?),wait_reason=NULL");
                String sql = update + switch (action) {
                    case AUTHORIZE, RECOVER -> " AND reason='awaiting_send'";
                    case MISSED -> " AND reason IS DISTINCT FROM 'awaiting_send'";
                    case RESOLVED -> " AND " + NEVER_RAN;
                };
                boolean fenced = action == Action.RECOVER || send.token() != null;
                if (fenced) sql += " AND send_claim IS NOT DISTINCT FROM ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    String state = action == Action.AUTHORIZE ? kind.state : "pending";
                    String reason = switch (action) {
                        case AUTHORIZE -> null;
                        case MISSED -> kind == Kind.PUSH ? "publication_dispatch_missed" : null;
                        case RECOVER, RESOLVED -> "dispatch_resolved_never_ran";
                    };
                    ps.setString(1, current ? state : "refused");
                    ps.setString(2, current ? reason : "work_item_invalidated");
                    ps.setObject(3, attempt);
                    ps.setString(4, id);
                    ps.setLong(5, generation);
                    ps.setString(6, kind.state);
                    if (fenced) ps.setObject(7, send.token());
                    if (ps.executeUpdate() != 1) return false;
                    if (action == Action.RECOVER && kind != Kind.VERIFY) releaseQueued(c, send);
                    return current;
                }
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    /** FactoryRunProjection.queued can re-arm only a definite dispatch failure with the same run identity. */
    private static void releaseQueued(Connection c, Coordinates send) throws SQLException {
        String sql = "UPDATE factory_run SET status='failed',failure_cause='DISPATCH_FAILED',ended_at=now()"
                + " WHERE status='queued' AND work_phase_attempt_id=? AND run_id=(SELECT run_id FROM "
                + send.kind().table + " WHERE attempt_id=?)";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, send.attempt());
            ps.setObject(2, send.attempt());
            ps.executeUpdate();
        }
    }
}
