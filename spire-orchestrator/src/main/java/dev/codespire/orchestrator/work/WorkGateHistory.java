package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkExternalClosure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.sql.SQLException;
import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

/** Locate the owning aggregate and resolve a gate against its decision history. */
@ApplicationScoped
class WorkGateHistory {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;

    String itemId(UUID gate) {
        try (var c = dataSource.getConnection();
             var ps = c.prepareStatement("SELECT work_item_id FROM work_item_gate WHERE id=?")) {
            ps.setObject(1, gate);
            try (var rows = ps.executeQuery()) {
                if (!rows.next()) throw new NotFoundException();
                return rows.getString(1);
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    WorkGate read(String id, UUID gateId) {
        return read(store.history(id), gateId);
    }

    static WorkGate read(List<EventEnvelope> history, UUID gateId) {
        // External completion clears the current pointer and supersedes every outstanding decision.
        boolean closed = false;
        for (var envelope : history.reversed()) {
            WorkItemEvent fact = (WorkItemEvent) envelope.payload();
            if (WorkExternalClosure.TICKET_CLOSED.equals(fact.milestone())) closed = true;
            WorkGate gate = fact.gate();
            if (gate != null && gateId.equals(gate.id()))
                return closed && "OPEN".equals(gate.state())
                        ? gate.resolve("SUPERSEDED", null, "system", WorkExternalClosure.EXTERNAL_CLOSURE, null) : gate;
        }
        throw new NotFoundException();
    }
}
