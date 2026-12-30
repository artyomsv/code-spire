package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.worksource.*;
import jakarta.inject.Inject;
import java.util.Set;
import java.time.Instant;
import java.util.UUID;

abstract class WorkTicketClosureFixture extends WorkScanFixture {
    @Inject WorkTicketClosure closure;

    WorkTicketClosure.Binding before() {
        return closure.beforeRead(sources.get(source).orElseThrow(), policies.get(repository).revision(), issue.ref());
    }

    WorkSource.Fetch.Found ticketRead(WorkIssueLocation location, WorkTicket.State state) {
        return new WorkSource.Fetch.Found(new WorkTicket(location, "TEST-title", "TEST-body", "closed",
                Set.of(LABEL), null, Instant.now(), state));
    }

    boolean close(WorkTicketClosure.Binding binding) {
        return closure.reconcile(binding, ticketRead(issue, WorkTicket.State.CLOSED));
    }

    void append(WorkItemEvent next) {
        selections.underLock(itemId, (c, history, item) -> {
            store.appendDecision(c, history, next, "TEST-fixture");
            return new WorkItemTransitions.Outcome(200, next.reason(), next);
        });
    }

    WorkItemEvent plan(String status, String reason) throws Exception {
        intake.accept(signed("900123"));
        return admittedPlan(status, reason);
    }

    WorkItemEvent admittedPlan(String status, String reason) {
        WorkItemEvent item = store.load(itemId);
        WorkProgress progress = item.progress().start(UUID.randomUUID(), "plan", Instant.now()).finish(7, 11, 2).reserve(true);
        WorkGate gate = new WorkGate(UUID.randomUUID(), 1, "OPEN", "plan", item.generation(), 2,
                item.policyRevision(), item.authority(), null, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                null, null, null, null);
        WorkItemEvent waiting = item.decision(item.policyRevision(), item.authority(), item.policy(), "plan",
                "waiting_approval", "approval_required", "GATE_OPENED", gate, progress).drafted(WorkDraft.admitted());
        append(waiting);
        if (!"waiting_approval".equals(status)) {
            WorkGate expired = gate.resolve("EXPIRED", null, null, null);
            append(WorkItemLifecycle.state(waiting, status, reason, "WORK_ITEM_REFUSED", expired, progress));
        }
        return store.load(itemId);
    }
}
