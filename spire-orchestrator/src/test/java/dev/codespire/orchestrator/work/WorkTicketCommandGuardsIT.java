package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** When the short form must not answer, and what an older gateway still sends (artyomsv/code-spire#621). */
@QuarkusTest
class WorkTicketCommandGuardsIT extends WorkTicketCommandFixture {

    /** The tracker's clock can be some seconds ahead, so a time just after the decision proves nothing. */
    @Test
    void aBareCommandInsideTheClockAllowanceIsRefused() throws Exception {
        WorkGate gate = planGate();
        wellAfter(gate);

        says(70201, "/approve", gate.openedAt().plus(WorkTicketCommands.CLOCK_ALLOWANCE));

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:command_before_decision"));
    }

    /** A tracker whose clock is ten minutes ahead: the comment arrives at once, so it cannot be from later than now. */
    @Test
    void aTimeInTheFutureCountsAsNow() throws Exception {
        WorkGate gate = planGate();
        clockAt(gate.openedAt().plusSeconds(5));

        says(70202, "/approve", gate.openedAt().plusSeconds(600));

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:command_before_decision"));
    }

    @Test
    void aBareCommandNeverAnswersAProtectedPathDecision() throws Exception {
        WorkGate gate = protectedPathGate();

        says(70203, "/approve", null);

        stillOpen(gate);
        assertEquals(1, receipts("command_refused:refusal_decision_required"));
        String body = posted(70203);
        assertTrue(body.contains("answered on the dashboard only"), body);
        assertFalse(body.contains(gate.id().toString()), body);
    }

    /** An older gateway sends the values of a complete command and no word. */
    @Test
    void aCompleteCommandFromAnOlderGatewayStillAnswers() throws Exception {
        WorkGate gate = planGate();

        fromAnOlderGateway(70204, command(gate));

        assertEquals("APPROVED", transitions.gateFromHistory(itemId, gate.id()).state());
        assertEquals(0, replies());
    }

    @Test
    void aCompleteRejectFromAnOlderGatewayStillRejects() throws Exception {
        WorkGate gate = planGate();

        fromAnOlderGateway(70205, command(gate).replaceFirst("/approve", "/reject"));

        assertEquals("REJECTED", transitions.gateFromHistory(itemId, gate.id()).state());
    }

    @Test
    void anyOtherTextFromAnOlderGatewayIsOnlyRecorded() throws Exception {
        WorkGate gate = planGate();

        fromAnOlderGateway(70206, "/approve");

        stillOpen(gate);
        assertEquals(1, receipts("recorded_comment"));
        assertEquals(0, replies());
    }

    private void fromAnOlderGateway(long id, String text) throws Exception {
        ObjectNode delivery = mapper.valueToTree(comment(new TicketComment(id, text, ALLOWED, null), "TEST-delivery-" + id));
        ObjectNode activity = (ObjectNode) delivery.path("signal").path("activity");
        assertNotNull(activity.remove("command"), "a gateway of this version names the command");
        intake.on(mapper.writeValueAsString(delivery));
    }

    /** The plan decision ends and one about protected files opens in its place. */
    private WorkGate protectedPathGate() throws Exception {
        WorkGate plan = planGate();
        opens(plan.resolve("SUPERSEDED", null, "TEST-ended", null));
        opens(new WorkGate(UUID.randomUUID(), 1, "OPEN", "build", plan.generation(), plan.itemRevision(), plan.policyRevision(),
                plan.authority(), plan.artifact(), plan.openedAt(), null, null, null, null, null,
                new WorkGate.Refusal(UUID.randomUUID(), "TEST-run", 1, List.of(new RunResult.BlockedChange("TEST-path", "TEST-rule")))));
        return store.load(itemId).gate();
    }

    private void opens(WorkGate gate) {
        WorkItemEvent item = store.load(itemId);
        append(item.decision(item.policyRevision(), item.authority(), item.policy(), gate.phase(), "waiting_approval",
                "push_gate_refused", "GATE_OPENED", gate, item.progress()));
    }
}
