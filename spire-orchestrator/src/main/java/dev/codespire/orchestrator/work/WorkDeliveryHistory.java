package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.orchestrator.work.WorkDelivery.Effect;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Completed deliveries and retired requests fence proposal recovery across crashes and generations. */
@ApplicationScoped
class WorkDeliveryHistory {
    @Inject DataSource dataSource;

    /** A replay or a stale branch lookup cannot turn the retired request into the new delivery. */
    boolean replaced(Effect effect, PullRequestRef pull) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_restart_close WHERE work_item_id=? AND pr_number=? AND state='applied'
                """)) {
            ps.setString(1, effect.item());
            ps.setLong(2, pull.number());
            try (ResultSet rows = ps.executeQuery()) { return rows.next(); }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    boolean completedDelivery(Effect effect) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT 1 FROM work_phase_attempt WHERE id=? AND work_item_id=? AND generation=? AND phase='deliver' AND state='completed'")) {
            ps.setObject(1,effect.attempt());ps.setString(2,effect.item());ps.setLong(3,effect.generation());
            try(ResultSet rs=ps.executeQuery()){return rs.next();}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
}
