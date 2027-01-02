package dev.codespire.runtime.docker;

import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.docker.DockerCheckImages.Answer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each fake operation advances the same monotonic clock that sets the verify deadline. */
class DockerVerifyExecutionTest implements DockerVerifyExecution.Containers {
    private final List<Long> deadlines = new ArrayList<>();
    private final List<Long> waits = new ArrayList<>();
    private final List<String> started = new ArrayList<>();
    private final List<String> killed = new ArrayList<>();
    private int checkCode;
    private Optional<Instant> completion = Optional.empty();
    private long startMillis = 100;
    private long now = Duration.ofSeconds(30).toNanos();
    private final DockerVerifyExecution execution = new DockerVerifyExecution(this, () -> now, Duration.ofSeconds(15));

    @Test void onlyStartAndWaitCountButEveryOperationSpendsTheSameBudget() {
        assertEquals(0, execution.runToExit("prepare").code());
        VerifyRun run = runChecks(Answer.HERE);

        assertEquals(List.of("prepare", "check-0", "check-1"), started);
        assertEquals(List.of("check-1"), killed);
        long deadline = Duration.ofSeconds(45).toNanos();
        assertEquals(List.of(deadline, deadline), deadlines);
        // Prepare takes 700 ms. Fetch and creation bring the first start to 4.3 s.
        // Execution, logs and the next fetch and creation bring the second start to 9 s.
        assertEquals(List.of(15L, 11L, 6L), waits);
        assertEquals(List.of(new VerifyRun.Check(0, 700, List.of("check-0")),
                new VerifyRun.Check(null, 6100, List.of("check-1"))), run.checks());
        assertTrue(run.timedOut());
    }

    @Test void missingCheckpointReportedAfterTheDeadlineStillPreventsAcceptance() {
        startMillis = 14_500;
        DockerVerifyExecution.Exit prepared = execution.runToExit("missing");

        assertTrue(prepared.timedOut());
        assertEquals(new VerifyRun(null, VerifyRun.Prepare.CHECKPOINT_MISSING, List.of(), false),
                DockerVerifyUnits.prepareFailure(prepared).orElseThrow());
    }

    @Test void failureBeforeDeadlineSurvivesADelayedWaitResponse() {
        // Start at 33.6 s, finish at 44.9 s, receive the wait response at 45.1 s.
        startMillis = 10_900;
        checkCode = 1;
        completion = Optional.of(Instant.ofEpochMilli(44_900));
        assertEquals(new VerifyRun("head", VerifyRun.Prepare.PREPARED,
                List.of(new VerifyRun.Check(1, 11_300, List.of("check-0"))), false), runChecks(Answer.HERE));
    }

    @Test void failureAfterDeadlineStillTimesOut() {
        startMillis = 10_900;
        checkCode = 1;
        completion = Optional.of(Instant.ofEpochMilli(45_050));
        VerifyRun run = runChecks(Answer.HERE);
        assertTrue(run.timedOut());
        assertEquals(List.of(new VerifyRun.Check(null, 11_500, List.of("check-0"))), run.checks());
    }

    @Test void missingCompletionTimeCannotMakeAnObservedFailureAcceptable() {
        startMillis = 10_900;
        checkCode = 1;
        assertEquals(new VerifyRun("head", VerifyRun.Prepare.PREPARED,
                List.of(new VerifyRun.Check(1, 11_500, List.of("check-0"))), false), runChecks(Answer.HERE));
    }

    @Test void lateCheckSuccessStillReportsNoExitCode() {
        startMillis = 10_900;
        VerifyRun run = runChecks(Answer.HERE);
        assertTrue(run.timedOut());
        assertEquals(List.of(new VerifyRun.Check(null, 11_500, List.of("check-0"))), run.checks());
    }

    @Test void slowStartReducesTheWaitAndALateSuccessIsATimeout() {
        startMillis = 14_500;
        DockerVerifyExecution.Exit prepared = execution.runToExit("late");
        assertEquals(new DockerVerifyExecution.Exit(0, true, 15_100), prepared);
        assertEquals(new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), true),
                DockerVerifyUnits.prepareFailure(prepared).orElseThrow());
        assertEquals(List.of(1L), waits);
    }

    @Test void startThatConsumesTheBudgetLeavesNoTimeToWait() {
        startMillis = 15_000;
        assertEquals(new DockerVerifyExecution.Exit(null, true, 15_000), execution.runToExit("slow"));
        assertTrue(waits.isEmpty());
        assertEquals(List.of("slow"), killed);
    }

    @Test void cleanupCannotTurnAnEarlyWaitFailureIntoATimeout() {
        startMillis = 14_500;
        assertEquals(new DockerVerifyExecution.Exit(null, false, 14_500), execution.runToExit("failed"));
        assertEquals(List.of("failed"), killed);
    }

    @Test void unavailableImageNeverStartsOrAccruesExecutionTime() {
        VerifyRun run = runChecks(Answer.UNAVAILABLE);
        assertEquals(new VerifyRun("head", VerifyRun.Prepare.PREPARED,
                List.of(new VerifyRun.Check(null, 0, List.of())), false, true), run);
        assertTrue(started.isEmpty());
    }

    @Test void expiredPullNeverStartsOrAccruesExecutionTime() {
        VerifyRun run = runChecks(Answer.OUT_OF_TIME);
        assertEquals(new VerifyRun("head", VerifyRun.Prepare.PREPARED,
                List.of(new VerifyRun.Check(null, 0, List.of())), true), run);
        assertTrue(started.isEmpty());
    }

    private VerifyRun runChecks(Answer answer) {
        DockerVerifyExecution.Checks checks = new DockerVerifyExecution.Checks("run", 2, (index, deadline) -> {
            deadlines.add(deadline);
            advance(answer == Answer.OUT_OF_TIME ? 15_000 : 2400);
            return answer;
        }, index -> {
            assertEquals(Answer.HERE, answer);
            advance(1200);
            return Optional.of("check-" + index);
        });
        return execution.runEach(checks, "head", () -> true);
    }

    private void advance(long millis) {
        now += Duration.ofMillis(millis).toNanos();
    }

    @Override public Instant now() {
        return Instant.EPOCH.plusNanos(now);
    }

    @Override public Optional<Instant> finishedAt(String id) {
        assertEquals("check-0", id);
        return completion;
    }

    @Override public void start(String id) {
        started.add(id);
        advance(startMillis);
    }

    @Override public Integer awaitExit(String id, long seconds) {
        waits.add(seconds);
        if (id.equals("failed")) throw new IllegalStateException("wait failed");
        if (id.equals("check-1")) {
            advance(seconds * 1000);
            throw new IllegalStateException("wait expired");
        }
        advance(600);
        return id.equals("missing") ? 3 : checkCode;
    }

    @Override public void killQuietly(String id) {
        killed.add(id);
        advance(800);
    }

    @Override public List<String> tailOf(String id) {
        advance(400);
        return List.of(id);
    }
}
