package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The stored answers that the broker has not taken: one that is always refused holds no other back, and a broker that is
 * away is not waited for once for each of them.
 */
@QuarkusTest
class UnsentOrderTest extends HeldBuildCase {

    /** Enough passes for any order: the chance to miss one of two each time is as good as none. */
    private static final int PASSES = 200;

    private static final int MORE_THAN_A_PASS = 21;

    private final List<RunResult> asked = new ArrayList<>();

    private void takes(Predicate<RunResult> isTaken) {
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                asked.add(result);
                return isTaken.test(result);
            }

            @Override
            public void post(RunResult result) {
                report(result);
            }
        };
    }

    private boolean isReadyOwed(RunCommand.ExecuteWorkRun build) {
        return runs.pendingResults().stream().anyMatch(result -> result.runId().equals(build.runId()));
    }

    @Test
    void aRefusedBuildHoldsNoOtherBack() {
        RunCommand.ExecuteWorkRun refused = fixture.waiting();
        RunCommand.ExecuteWorkRun other = fixture.waiting();
        takes(result -> !result.runId().equals(refused.runId()));

        for (int pass = 0; pass < PASSES && isReadyOwed(other); pass++) {
            fixture.builds.flushResults();
        }

        assertTrue(isReadyOwed(refused));
        assertTrue(!isReadyOwed(other), "it waits behind a result that nobody will ever take");
    }

    @Test
    void aBrokerThatIsAwayIsAskedForOneBuildInAPass() {
        fixture.waiting();
        fixture.waiting();
        fixture.waiting();
        takes(result -> false);

        fixture.builds.flushResults();

        assertEquals(1, asked.size(), "each more waits for the same broker");
    }

    /** The two are different messages: a large ready can be refused for good, and the end of its run is small. */
    @Test
    void aRefusedReadyDoesNotHoldBackTheEndOfItsRun() {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        runs.terminal(superseded(build));
        takes(result -> !(result instanceof RunResult.RunWorkReady));

        fixture.builds.flushResults();

        assertEquals(List.of(RunResult.RunWorkReady.class, RunResult.RunFailed.class),
                asked.stream().map(Object::getClass).toList());
    }

    /** A permit that goes back is waited for only while it lives. */
    @Test
    void aRefusedBuildDoesNotHoldBackAPermitThatGoesBack() {
        fixture.waiting();
        RunCommand.PublishWorkRun permit = permitOf(fixture.waiting());
        assertTrue(declined.decline(permit));
        takes(result -> !(result instanceof RunResult.RunWorkReady));

        fixture.builds.flushResults();

        assertTrue(declined.unreported().stream().noneMatch(report -> report.runId().equals(permit.runId())));
    }

    /** Behind a broker that was away more answers can wait than a pass reads of any run, and these are owed now. */
    @Test
    void ofTheRunsThatAreNamedEveryAnswerIsSentAndNoOther() {
        List<String> named = new ArrayList<>();
        for (int i = 0; i < MORE_THAN_A_PASS; i++) {
            RunCommand.ExecuteWorkRun build = fixture.waiting();
            assertTrue(declined.decline(permitOf(build)));
            named.add(build.runId());
        }
        RunCommand.ExecuteWorkRun other = fixture.waiting();
        takes(result -> true);

        fixture.builds.answers.send(UnsentRows.of(named));

        assertEquals(Set.copyOf(named), runsOf(RunResult.RunWorkReady.class));
        assertEquals(Set.copyOf(named), runsOf(RunWorkStoreUnavailable.class));
        assertTrue(isReadyOwed(other));
    }

    /** By its name, and not as one of the few that a pass over any run reads: its item waits for this answer. */
    @Test
    void aBuildThatEndedSendsItsOwnAnswer() {
        fixture.waiting();
        RunCommand.ExecuteWorkRun build = fixture.command();
        takes(result -> true);

        fixture.build(build);

        assertEquals(List.of(build.runId()), asked.stream().map(RunResult::runId).toList());
    }

    private Set<String> runsOf(Class<? extends RunResult> kind) {
        return asked.stream().filter(kind::isInstance).map(RunResult::runId).collect(Collectors.toSet());
    }

    @Test
    void aRefusedCheckHoldsNoOtherBack() {
        List<UUID> attempts = finishedChecks(2);
        fixture.checks.reporter = new RunVerificationReporter() {
            @Override
            public boolean report(RunVerification result) {
                return result instanceof RunVerification.RunWorkVerified verified
                        && !verified.verification().attemptId().equals(attempts.getFirst());
            }
        };

        for (int pass = 0; pass < PASSES && verifies.isOpen(attempts.getLast()); pass++) {
            fixture.checks.flush();
        }

        assertTrue(verifies.isOpen(attempts.getFirst()));
        assertTrue(!verifies.isOpen(attempts.getLast()), "it waits behind a result that nobody will ever take");
    }

    private List<UUID> finishedChecks(int count) {
        fixture.checks.reporter = new RunVerificationReporter() {
            @Override
            public boolean report(RunVerification result) {
                return false;
            }
        };
        List<UUID> attempts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
            fixture.runtime.passes.add(check.attemptId());
            fixture.check(check);
            attempts.add(check.attemptId());
        }
        return attempts;
    }

    /** A pass reads only some of the rows. In a fixed order the same refused ones could fill it for ever. */
    @Test
    void theAnswersChangeTheirPlaces() {
        finishedChecks(5);
        for (int i = 0; i < 5; i++) {
            assertTrue(declined.decline(permitOf(fixture.waiting())));
        }

        assertChanges(() -> runs.pendingResults().stream().map(RunResult::runId).toList());
        assertChanges(() -> verifies.unsent().stream().map(RunVerification.RunWorkVerified::runId).toList());
        assertChanges(() -> declined.unreported().stream().map(RunResult::runId).toList());
    }

    private static void assertChanges(Supplier<List<String>> read) {
        Set<List<String>> orders = new HashSet<>();
        for (int pass = 0; pass < 20; pass++) {
            orders.add(read.get());
        }
        assertTrue(orders.size() > 1, "the same order in each pass: " + orders);
    }
}
