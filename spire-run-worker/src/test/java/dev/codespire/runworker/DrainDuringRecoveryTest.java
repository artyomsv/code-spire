package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** A publication that a dead worker left comes with no command, so its recovery itself must hold a drain open. */
@QuarkusTest
class DrainDuringRecoveryTest extends HeldBuildCase {

    @Test
    void aDrainWaitsForARecoveryUntilItsAnswerIsSent() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        assertTrue(publications.claim(permitOf(held)));
        leases.preserve(held.runId()); // As a worker leaves it that is gone.
        List<List<String>> whilePublished = new CopyOnWriteArrayList<>();
        List<List<String>> whileSent = new CopyOnWriteArrayList<>();
        fixture.runtime.duringPublication = () -> whilePublished.add(fixture.builds.hand.names());
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                if (result instanceof RunResult.RunFinished && result.runId().equals(held.runId())) {
                    whileSent.add(fixture.builds.hand.names());
                }
                return true;
            }
        };

        fixture.builds.recover();

        assertEquals(List.of(List.of(held.runId())), whilePublished);
        assertEquals(List.of(List.of(held.runId())), whileSent, "a stop that comes now would lose the report");
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }
}
