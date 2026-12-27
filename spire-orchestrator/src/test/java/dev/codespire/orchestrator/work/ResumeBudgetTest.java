package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.contract.work.WorkItemLifecycle.EntryMode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResumeBudgetTest {
    private ResumeBudget budget(long spent, long limit) {
        WorkProgress progress = new WorkProgress(null, null, null, false, null, spent, 0, 0, 0, 0);
        return ResumeBudget.of(progress, new WorkPolicyLimits(3600, limit, 10, 100, 100, 100, Set.of()));
    }

    @Test
    void completedEmptyStepDoesNotNeedAnotherRunUntilARebuild() {
        WorkRunBinding binding = new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64));
        WorkExecution empty = new WorkExecution("TEST-empty", binding, "a".repeat(40), null, null, null);
        WorkSteps steps = WorkSteps.of(4).completedWith(new WorkSteps.StepResult(0, empty, true, false));
        ResumeBudget exact = budget(2, 5);
        assertEquals(new ResumeBudget.Cost(1, 3, false), exact.continuing("build", steps, EntryMode.STEP, 1));
        assertEquals(new ResumeBudget.Cost(0, 4, true), exact.rebuilding(steps.total()));
        assertEquals("maxRunsPerItem", budget(2, 4).continuing("build", steps, EntryMode.STEP, 1).refusal());
        assertNull(budget(1, 5).rebuilding(steps.total()).refusal());
        assertEquals(new ResumeBudget.Cost(0, null, false), exact.unknown());
    }

    @Test
    void exhaustedPlanRunsStillAllowReviewLandAndSeparatelyBudgetedRepairs() {
        ResumeBudget exhausted = budget(6, 5);
        assertEquals(0, exhausted.remaining());
        for (String phase : List.of("review", "land")) {
            assertEquals(new ResumeBudget.Cost(0, 0, false), exhausted.continuing(phase, null, EntryMode.ORDINARY, 1));
        }
        for (EntryMode mode : List.of(EntryMode.REVIEW_FIX, EntryMode.LAND_FIX)) {
            assertEquals(new ResumeBudget.Cost(1, 1, false), exhausted.continuing("build", WorkSteps.of(4), mode, 1));
            assertEquals(new ResumeBudget.Cost(1, 1, true), budget(4, 5).continuing("build", null, mode, 0));
        }
    }
}
