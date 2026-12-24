package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A recovery that publishes is work in hand, so a drain waits for it. */
@QuarkusTest
class DrainDuringRecoveryTest extends HeldBuildCase {

    @Test
    void aDrainWaitsForARecoveryThatPublishes() {
        List<String> inHand = new ArrayList<>();
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        fixture.runtime.publisher = allowed -> {
            inHand.addAll(fixture.builds.hand.names());
            return HeldBuildFixture.PUSHED;
        };
        assertTrue(publications.claim(permitOf(held)));

        new HeldPublication(fixture.builds, fixture.runtime).publish(rowOf(held), new RunHandle(held.runId(), held.runId()));

        assertEquals(List.of(held.runId()), inHand);
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }
}
