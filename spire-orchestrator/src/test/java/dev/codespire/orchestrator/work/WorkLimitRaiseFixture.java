package dev.codespire.orchestrator.work;

import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicyLimits;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Items with a generated plan that stop at a limit, and the raises that are refused (artyomsv/code-spire#755). */
abstract class WorkLimitRaiseFixture extends WorkStepsFixture {
    static final String STEP_ONE = "2".repeat(40);
    static final String TWO_RUNS = "TEST-two-runs";
    static final long WALL = 7200;
    static final long MORE_WALL = 14400;

    static WorkLimitRaise.Numbers runs(long value) {
        return new WorkLimitRaise.Numbers(3600, value, 20, WALL, 2_000_000, 40, 15);
    }

    static WorkPolicyLimits limits(long runs, long wall) {
        return new WorkPolicyLimits(3600, runs, 20, wall, 2_000_000, 40, Set.of("TEST-sensitive/**"));
    }

    /** Step 1 needed both runs of the item, so step 2 was refused at the limit. */
    String stoppedBeforeStepTwo(int number) throws Exception {
        String id = building("two-runs", number, 2);
        failVerify(id, "1".repeat(40), "TEST-decision-1-first-try");
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        passStep(id, STEP_ONE, "TEST-decision-1");
        assertState(store.load(id), "build", "stopped", "policy_cap_reached");
        return id;
    }

    /** A plan of one step whose build ends when the item has used {@code wall} seconds. */
    String builtWithin(int number, long wall) throws Exception {
        String id = building("autonomous", number, 1);
        RunCommand.ExecuteWorkRun build = last();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), STEP_ONE, List.of("TEST-task.txt"), Map.of("INPUT", 1L),
                wall - store.load(id).progress().wallSeconds()).withStepSummary(new StepSummary(List.of("TEST-decision-1"), List.of(), List.of())));
        return id;
    }

    /** The raise is refused with this reason, and nothing of it is recorded. */
    void refused(String id, LimitRaiseCalls.Raise raise, String reason) {
        int before = store.history(id).size();
        WorkItemEvent item = store.load(id);
        LimitRaiseCalls.post(id, before, raise).statusCode(409).body("reason", equalTo(reason));
        assertEquals(before, store.history(id).size());
        assertEquals(item, store.load(id));
    }
}
