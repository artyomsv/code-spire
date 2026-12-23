package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.work.WorkItemTransitions.Locked;
import dev.codespire.orchestrator.work.WorkItemTransitions.Observation;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/** A reservation, its one send claim and the final decision share this lock order. */
@ApplicationScoped
class WorkResumeLocks {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject BuildDefaults defaults;
    @Inject WorkItemTransitions transitions;

    Outcome run(String id, WorkResumePreview.Checked checked, Locked body) {
        Observation observed = checked.observation();
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (!transitions.current(c, observed)) return new Outcome(503, "authority_changed_during_read", transitions.require(id));
                if (defaults.get(c, observed.source().repositoryId(), true).revision() != checked.setupRevision())
                    return new Outcome(409, "build_defaults_changed", transitions.require(id));
                WorkItemTransitions.lockItem(c, id);
                List<EventEnvelope> history = store.history(id);
                return body.apply(c, history, (WorkItemEvent) history.getLast().payload());
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            catch (java.io.IOException failure) { throw new IllegalStateException("Cannot persist operator resume", failure); }
        });
    }
}
