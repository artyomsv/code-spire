package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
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

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;

    /** A crash before authorization leaves proof that neither external write was sent. */
    void recoverDelivery() {
        reset("""
                UPDATE work_delivery_effect SET state=CASE state WHEN 'publishing' THEN 'pending' ELSE 'pushed' END,reason=NULL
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

    boolean authorize(Kind kind, String id, long generation, UUID attempt) {
        return change(kind, id, generation, attempt, true);
    }

    /** Only a definite miss on the still-running attempt can become pending again. */
    void missed(Kind kind, String id, long generation, UUID attempt) {
        change(kind, id, generation, attempt, false);
    }

    private boolean change(Kind kind, String id, long generation, UUID attempt, boolean sending) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                WorkItemEvent item = (WorkItemEvent) store.history(id).getLast().payload();
                boolean current = generation == item.generation() && "active".equals(item.workflowStatus())
                        && kind.matches(item.phase()) && attempt.equals(item.progress().attemptId());
                String sql = kind.update() + (sending ? " AND reason='awaiting_send'" : "");
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, !current ? "refused" : sending ? kind.state : "pending");
                    String reason = !sending && kind == Kind.PUSH ? "publication_dispatch_missed" : null;
                    ps.setString(2, current ? reason : "work_item_invalidated");
                    ps.setObject(3, attempt);
                    ps.setString(4, id);
                    ps.setLong(5, generation);
                    ps.setString(6, kind.state);
                    return ps.executeUpdate() == 1 && current;
                }
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }
}
