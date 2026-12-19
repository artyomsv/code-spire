package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/**
 * Repeat idempotent revocations until a terminal run is observed, including after a lost control delivery.
 *
 * <p>A run that waits at its checkpoint is sent its hold for a window only, and at least once however old the row is:
 * an outage longer than the window must not drop a hold that was never sent. A takeover or a closed ticket starts the
 * window again ({@link WorkRunHoldOutbox#holdRunsAgainOf}). The run worker ends such a run with a
 * cancelled result, which stops the resend; but a run that the worker retired by itself (replaced by a retry or a
 * later step, or an empty step) answers nothing and keeps {@code awaiting_delivery} with no end, and its hold was sent
 * every few seconds for ever. Such a run has no compute, and it cannot be published without a permit. A run that
 * still builds keeps the resend with no limit.
 */
@ApplicationScoped
public class WorkRunHolds {
    @Inject DataSource dataSource;
    @Inject RunCommandEmitter emitter;
    /** How long a hold is sent again to a run that waits at its checkpoint. */
    @ConfigProperty(name="spire.work-hold-resend-seconds",defaultValue="3600")
    long resendSeconds;
    private List<RunCommand.HoldWorkRun> pending() {
        List<RunCommand.HoldWorkRun> pending=new ArrayList<>();
        try(Connection c=dataSource.getConnection();var ps=c.prepareStatement("""
                SELECT h.* FROM work_run_hold_outbox h JOIN factory_run r ON r.run_id=h.run_id
                WHERE r.ended_at IS NULL AND (r.status<>'awaiting_delivery' OR h.last_sent_at IS NULL
                    OR h.created_at > now() - make_interval(secs => ?))
                ORDER BY h.last_sent_at NULLS FIRST,h.created_at LIMIT 20
                """)) {
            ps.setDouble(1,resendSeconds);
            ResultSet rs=ps.executeQuery();
            while(rs.next())pending.add(new RunCommand.HoldWorkRun(rs.getString("run_id"),new WorkRunBinding(
                    rs.getString("work_item_id"),rs.getLong("generation"),rs.getObject("build_attempt_id",UUID.class),rs.getString("preparation_binding"))));
            return pending;
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    @Scheduled(every="${spire.work-delivery-interval:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP,skipExecutionIf=Scheduled.ApplicationNotRunning.class)
    public void drain() {
        for(RunCommand.HoldWorkRun hold:pending()) {
            try {emitter.control(hold);}
            catch(RuntimeException unavailable){continue;}
            try(Connection c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE work_run_hold_outbox SET last_sent_at=now() WHERE run_id=?")) {
                ps.setString(1,hold.runId());ps.executeUpdate();
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        }
    }
}
