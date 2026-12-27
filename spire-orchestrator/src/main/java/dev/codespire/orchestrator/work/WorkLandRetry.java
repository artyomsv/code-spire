package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/** A new land decision on an item that land handed over: Retry land, and the last part of Raise limits at land. */
@ApplicationScoped
public class WorkLandRetry {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject DataSource dataSource;
    @Inject WorkClock clock;

    /**
     * What a new land decision is made of.
     *
     * @param selected the item under the policy and the authority observed now
     * @param request the command, whose operator and note go on the event
     * @param head the pull request's head as the forge reported it, read before the lock
     */
    record Retry(WorkItemEvent selected, WorkItemControl.LandRequest request, String head) {}

    /**
     * Retry land (spec §7.6, A3) under the lock: only an item land handed over, only at the revision the operator saw,
     * and only while the pull request still holds the head that was verified and reviewed, so no gate opens on a head
     * nobody reviewed. The policy and authority are the ones observed now, so the gate binds the current policy
     * revision. The operator, the note and the head read are recorded on the same event.
     *
     * @param head the pull request's head as the forge reported it, read before the lock
     */
    Outcome controlled(WorkItemControl.LandRequest request, WorkItemTransitions.Observation observed, String head) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (!transitions.current(c, observed)) return new Outcome(503, "authority_changed_during_read", transitions.require(request.id()));
                WorkItemTransitions.lockItem(c, request.id());
                List<EventEnvelope> history = store.history(request.id());
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                WorkPolicy.Selection selection = transitions.select(observed, item);
                Outcome refused = refusal(history, new Retry(item, request, head), selection);
                if (refused != null) return refused;
                WorkItemEvent selected = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()), selection,
                        item.phase(), item.workflowStatus(), item.reason(), item.milestone(), item.gate(), item.progress());
                return opened(c, history, new Retry(selected, request, head));
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            catch (IOException failure) { throw new IllegalStateException("Cannot persist retry land", failure); }
        });
    }

    private static Outcome refusal(List<EventEnvelope> history, Retry retry, WorkPolicy.Selection selection) {
        WorkItemEvent item = retry.selected();
        if (history.size() != retry.request().expected()) return new Outcome(409, "work_item_changed", item);
        if (!WorkItemLifecycle.landHandedOver(item) || item.progress().execution() == null) return new Outcome(409, "retry_land_unavailable", item);
        if (!Objects.equals(retry.head(), item.progress().execution().head())) return new Outcome(409, "land_head_moved", item);
        // Land approval is the only land mode that merges; a policy that no longer asks for it has nothing to retry.
        boolean approves = selection.selected() != null && "approve".equals(selection.effective().get(WorkPolicy.Phase.LAND));
        return approves ? null : new Outcome(409, "retry_land_unavailable", item);
    }

    /**
     * Opens the new land gate and records this command's operator, note and head on it, never those of an earlier command.
     * The caller holds the item lock and has checked the revision, the head and the land mode.
     */
    Outcome opened(Connection c, List<EventEnvelope> history, Retry retry) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkItemEvent commanded = retry.selected().controlled(WorkLandTransitions.recorded(item)
                .action(retry.request().subject(), retry.request().note(), retry.head()));
        WorkItemEvent next = WorkItemLifecycle.retryLandGate(commanded, item,
                new WorkItemLifecycle.GateOpening(history.size(), clock.now(), UUID.randomUUID()));
        store.appendDecision(c, history, next, "retry-land:" + UUID.randomUUID());
        return new Outcome(200, next.reason(), next);
    }
}
