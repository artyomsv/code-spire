package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Chooses the worker of a run that does not wait for a slot: a {@code /fix} and a manual run. A free worker, or the least
 * loaded one. It takes no lock, because its row is in the counts of every claim already.
 */
@ApplicationScoped
public class RunPlacement {

    private static final Logger LOG = Logger.getLogger(RunPlacement.class);

    @Inject
    DataSource dataSource;

    @Inject
    FactorySlots slots;

    /** Never throws: a run whose worker cannot be chosen goes by its key, as before. */
    public RunTarget place(String runId) {
        try (Connection c = dataSource.getConnection()) {
            RunTarget target = slots.usage(c).target(runId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE factory_run SET dispatched_to = ? WHERE run_id = ? AND status = 'queued'")) {
                ps.setString(1, target.workerId());
                ps.setString(2, runId);
                ps.executeUpdate();
            }
            return target;
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "no run worker could be chosen for run %s; it goes to any of them", runId);
            return RunTarget.BY_KEY;
        }
    }
}
