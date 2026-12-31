package dev.codespire.contract.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkClosureEvidenceTest {
    @Test
    void closureEvidenceSurvivesReplayOnlyOnTheClosureDecision() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        WorkItemEvent closure = WorkExternalClosure.decide(List.of(WorkItemEventTest.item())).orElseThrow();
        List<WorkItemEvent.ClosureDelivery> deliveries = List.of(new WorkItemEvent.ClosureDelivery(1, "https://forge.example.test/1", true),
                new WorkItemEvent.ClosureDelivery(2, "https://forge.example.test/2", false));
        List<WorkItemEvent.ClosureDelivery> input = new ArrayList<>(deliveries);
        WorkItemEvent recorded = closure.withClosureDeliveries(input);
        input.clear();
        assertEquals(deliveries, recorded.closureDeliveries());
        assertThrows(UnsupportedOperationException.class, () -> recorded.closureDeliveries().clear());
        assertEquals(recorded, mapper.readValue(mapper.writeValueAsBytes(recorded), WorkItemEvent.class));
        assertEquals(deliveries, recorded.controlled(null).drafted(null).stepped(null)
                .withMilestone(WorkExternalClosure.TICKET_CLOSED).closureDeliveries());
        assertTrue(recorded.withMilestone("POLICY_CLAMPED").closureDeliveries().isEmpty());
        assertTrue(recorded.readmit().closureDeliveries().isEmpty());

        ObjectNode old = mapper.valueToTree(recorded);
        old.remove("closureDeliveries");
        assertEquals(closure, mapper.treeToValue(old, WorkItemEvent.class));
    }
}
