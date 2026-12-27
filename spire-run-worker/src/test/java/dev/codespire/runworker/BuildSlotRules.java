package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What holds for every number of build slots (artyomsv/code-spire#668). */
abstract class BuildSlotRules extends BuildSlotsCase {

    /** Long enough for a command that a free thread would take. */
    private static final long A_WHILE_MS = 1500;

    abstract int slots();

    private void fillTheSlots() throws Exception {
        for (int i = 0; i < slots(); i++) {
            send(BUILD_LANE, commands.command());
        }
        await(() -> arm.started.size() == slots());
    }

    @Test
    void oneMoreBuildStartsOnlyWhenOneEnds() throws Exception {
        fillTheSlots();
        RunCommand.ExecuteWorkRun next = commands.command();
        send(BUILD_LANE, next);

        Thread.sleep(A_WHILE_MS);
        assertEquals(slots(), arm.started.size(), "a build started although every slot was taken");
        arm.end(arm.started.getFirst());

        await(() -> arm.started.size() == slots() + 1);
        assertEquals(next.runId(), arm.started.getLast());
        assertEquals(slots(), arm.mostAtOnce());
    }

    @Test
    void aBuildACheckADraftAndAFixShareTheSlots() throws Exception {
        List<RunCommand> kinds = List.of(check(), draft(), commands.command(), fix());
        for (RunCommand kind : kinds) {
            send(BUILD_LANE, kind);
        }

        for (int ended = 0; ended < kinds.size(); ended++) {
            int next = Math.min(kinds.size(), ended + slots());
            await(() -> arm.started.size() == next);
            arm.end(arm.started.get(ended));
        }

        await(arm.working::isEmpty);
        assertEquals(new HashSet<>(kinds.stream().map(BuildSlotsCase::nameOf).toList()), Set.copyOf(arm.started));
        assertEquals(kinds.size(), arm.started.size());
        assertEquals(slots(), arm.mostAtOnce());
    }

    @Test
    void aReviewStartsWhileEverySlotIsTaken() throws Exception {
        fillTheSlots();
        RunCommand.ExecuteReviewRun review = review();

        send(REVIEW_LANE, review);

        await(() -> arm.started.contains(review.runId()));
        assertEquals(slots() + 1, arm.working.size());
    }

    @Test
    void aCancelTakesEffectWhileEverySlotIsTaken() throws Exception {
        RunCommand.ExecuteRun fix = fix();
        send(BUILD_LANE, fix);
        for (int i = 1; i < slots(); i++) {
            send(BUILD_LANE, commands.command());
        }
        await(() -> arm.started.size() == slots());

        send(CONTROL_LANE, new RunCommand.CancelRun(fix.runId(), "TEST cancel"));

        await(() -> arm.touched.contains("cancel " + fix.runId()));
        await(() -> !arm.working.contains(fix.runId()));
    }

    @Test
    void aWaitingBuildIsPublishedWhileEverySlotIsTaken() throws Exception {
        RunCommand.ExecuteWorkRun waiting = waitingBuild();
        fillTheSlots();

        send(CONTROL_LANE, HeldBuildFixture.permitOf(waiting));

        await(() -> arm.touched.contains("publish " + waiting.runId()));
        assertEquals(slots(), arm.working.size());
    }

    @Test
    void aRedeliveredCommandStartsNothing() throws Exception {
        RunCommand.ExecuteWorkRun first = commands.command();
        RunCommand.ExecuteWorkRun second = commands.command();
        send(BUILD_LANE, first);
        await(() -> arm.started.contains(first.runId()));

        send(BUILD_LANE, first);
        send(BUILD_LANE, second);
        arm.end(first.runId());
        await(() -> arm.started.contains(second.runId()));
        arm.end(second.runId());

        await(() -> arm.working.isEmpty() && registry.size() == 0);
        assertEquals(List.of(first.runId(), second.runId()), arm.started);
        assertTrue(runs.find(first.runId()).isPresent());
    }
}
