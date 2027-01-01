package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** To make an image takes minutes, so a stop of the worker often comes then. */
@QuarkusTest
class StoppedImageMakingTest extends HeldBuildCase {

    @Test
    void aStoppingWorkerLeavesTheCheckToTheNextOne() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting()).withImages(List.of(CheckImagesCase.JDK));
        fixture.checks.successors.maxWallClockSeconds = 60;
        fixture.checks.images = new CheckImages() {
            @Override
            Resolved resolve(RunCommand.VerifyWork asked, String agentImage, BooleanSupplier mayContinue) {
                fixture.checks.registry.stop();
                assertFalse(mayContinue.getAsBoolean(), "the work on the images is told");
                throw new NoCheckImages(NoCheckImages.Why.NOT_WANTED);
            }
        };

        fixture.check(check);

        fixture.checks.recover();
        assertNull(fixture.checked.get(check.attemptId()), "the next worker reports this check");
        assertFalse(verifies.isMine(check.attemptId()), "the stopped worker gave it up");
        assertTrue(verifies.endable(RuntimeType.DOCKER, Set.of()).stream()
                .anyMatch(row -> row.attemptId().equals(check.attemptId())));
        assertEquals(List.of(), fixture.runtime.removals);
    }
}
