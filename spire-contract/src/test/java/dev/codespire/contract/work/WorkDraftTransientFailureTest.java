package dev.codespire.contract.work;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static dev.codespire.contract.work.WorkDraftLifecycleTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkDraftTransientFailureTest {
    @ParameterizedTest
    @ValueSource(strings = {"spec", "plan"})
    void transientFailuresFinishBeforeCheckingSpendAndBudget(String phase) {
        WorkItemEvent item = new WorkDraftLifecycleTest().admit(profile("auto", "approve", "approve"));
        if ("plan".equals(phase))
            item = WorkDraftLifecycle.approved(WorkDraftLifecycle.written(enter(item, false, WorkItemLifecycle.EntryMode.DRAFT), WRITTEN, USAGE));
        WorkItemEvent active = enter(item, false, WorkItemLifecycle.EntryMode.DRAFT);
        WorkDraftLifecycle.RunUsage usage = new WorkDraftLifecycle.RunUsage(7, 23, 1, true);
        for (int starts = 0; starts <= 2; starts++) {
            WorkItemEvent next = WorkDraftLifecycle.transientFailure(active, usage, starts);
            assertEquals(starts == 2 ? "draft_run_failed" : "draft_retry_pending", next.reason());
            assertEquals(phase, next.phase());
            assertEquals(active.draft(), next.draft());
            assertEquals(active.progress().finish(7, 23, 1), next.progress());
            assertFalse(next.progress().reserved());
        }
        assertEquals("run_usage_unknown", WorkDraftLifecycle.transientFailure(active,
                new WorkDraftLifecycle.RunUsage(1, 0, 1, false), 0).reason());
        assertEquals(phase + " / stopped / policy_cap_reached", state(WorkDraftLifecycle.transientFailure(active,
                new WorkDraftLifecycle.RunUsage(7200, 0, 1, true), 1)));
    }
}
