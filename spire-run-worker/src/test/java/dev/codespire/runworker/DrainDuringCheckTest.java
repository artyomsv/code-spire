package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a check still holds a drain open for once its command is over (artyomsv/code-spire#678). */
@QuarkusTest
class DrainDuringCheckTest extends HeldBuildCase {

    private boolean isBrokerThere;

    private RunCommand.VerifyWork check;

    @BeforeEach
    void aBrokerThatIsAway() {
        check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.runtime.passes.add(check.attemptId());
        fixture.checks.reporter = new RunVerificationReporter() {
            @Override
            public boolean report(RunVerification result) {
                return isBrokerThere;
            }
        };
    }

    private List<String> unsent() {
        return List.of("check " + check.attemptId() + " of " + check.runId() + " (its answer is not sent)");
    }

    private void assertInHandUntilTheBrokerIsBack() {
        assertEquals(unsent(), fixture.checks.hand.names());

        fixture.checks.recover();
        assertEquals(unsent(), fixture.checks.hand.names(), "the broker is still away");

        isBrokerThere = true;
        fixture.checks.recover();
        assertTrue(fixture.checks.hand.isEmpty(), "a drain would never end");
    }

    @Test
    void aDrainWaitsForAResultThatTheBrokerDidNotTake() {
        fixture.check(check);

        assertInHandUntilTheBrokerIsBack();
    }

    /** Its row still says that it runs, and this worker's recovery ends it. */
    @Test
    void aDrainWaitsForACheckThatFailedWithNoStoredResult() {
        fixture.checks.registry = new RunRegistry() {
            @Override
            public void register(String runId, String harness, RunHandle handle, RunNotes notes) {
                throw new IllegalStateException("TEST failure in the check");
            }
        };

        assertThrows(IllegalStateException.class, () -> fixture.check(check));

        assertInHandUntilTheBrokerIsBack();
    }

    /** A database that gives no answer says nothing about the broker. */
    @Test
    void aCheckWhoseRowCannotBeReadCountsAsUnsent() {
        fixture.checks.store = new WorkVerifyStore() {
            @Override
            boolean isOpen(UUID attempt) {
                throw new IllegalStateException("TEST database away");
            }
        };

        new UnsentChecks(fixture.checks).keep(check);

        assertEquals(unsent(), fixture.checks.hand.names());
    }

    @Test
    void aResultThatAnotherWorkerSentHoldsNoDrainOpen() {
        fixture.check(check);
        verifies.sent(check.attemptId());

        fixture.checks.recover();

        assertTrue(fixture.checks.hand.isEmpty());
    }
}
