package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.LaneWork;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A first build and one that continues are different lane work: an arm may run the first and refuse the second. */
class HeldLaneWorkTest {
    private static final String RUN = "run::github:TEST-work/app:TEST-lane:1";
    private static final WorkRunBinding WORK = new WorkRunBinding("TEST-work", 1, UUID.randomUUID(), "c".repeat(64));
    private static final RunCommand.ExecuteRun FIRST = new RunCommand.ExecuteRun(RUN, new RepoRef("TEST-work", "app"),
            "https://forge.example.test/TEST-work/app.git", "main", "b".repeat(40), "spire/work-TEST", "TEST instruction",
            "TEST-harness", "TEST-model", "TEST-image", List.of(), 60, "TEST-scm", "TEST-harness");

    @Test
    void aBuildFromTheBaseOnANewBranchIsAFirstBuild() {
        assertEquals(LaneWork.HELD_BUILD, HeldLaneWork.of(new RunCommand.ExecuteWorkRun(FIRST, WORK)));
    }

    @Test
    void aBuildThatStartsFromAnotherRunContinues() {
        RunCommand.ExecuteRun retried = FIRST.fromCheckpoint("TEST-previous", "a".repeat(40));

        assertEquals(LaneWork.CONTINUED_BUILD, HeldLaneWork.of(new RunCommand.ExecuteWorkRun(retried, WORK)));
    }

    @Test
    void aLaterPlanStepContinues() {
        RunCommand.ExecuteRun step = FIRST.fromCheckpoint("TEST-previous", "a".repeat(40));

        assertEquals(LaneWork.CONTINUED_BUILD,
                HeldLaneWork.of(new RunCommand.ExecuteWorkRun(step, WORK).requiringCheckpoint()));
    }

    @Test
    void aLandFixOnTheItemsOwnBranchContinues() {
        RunCommand.ExecuteWorkRun fix = new RunCommand.ExecuteWorkRun(FIRST.onExistingBranch("main"), WORK)
                .withMergedBaseTip("d".repeat(40));

        assertEquals(LaneWork.CONTINUED_BUILD, HeldLaneWork.of(fix));
    }
}
