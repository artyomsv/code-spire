package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkExternalClosure;
import jakarta.ws.rs.NotFoundException;
import java.util.List;
import java.util.UUID;

final class WorkGateHistory {
    private WorkGateHistory() {}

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
