package dev.codespire.contract.work;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkDraftRestartTest {
    @Test
    void startOverRequiresSuspensionAndPreservesTheAdmissionCeiling() {
        WorkItemEvent item = new WorkDraftLifecycleTest().registeredItem();
        WorkControl operator = new WorkControl(null, null, null, null, null, "TEST-admin", "TEST-note", "TEST-base");
        assertThrows(IllegalStateException.class, () -> WorkDraftLifecycle.startOver(item, operator));
        WorkItemEvent suspended = item.decision(item.policyRevision(), item.authority(), item.policy(), "build",
                "suspended", "human_takeover", "HUMAN_TAKEOVER", null, item.progress().withSteps(1));
        WorkItemEvent next = WorkDraftLifecycle.startOver(suspended, operator);
        assertEquals(item.generation() + 1, next.generation());
        assertEquals(item.admittedModes(), next.admittedModes());
        assertEquals(item.admittedLimits(), next.admittedLimits());
        assertEquals("OPERATOR_RESUMED", next.milestone());
        assertEquals(operator, next.control());
        assertEquals(WorkDraft.admitted(), next.draft());
        assertNull(next.preparation());
        assertNull(next.steps());
        assertEquals(0, next.progress().steps());
    }
}
