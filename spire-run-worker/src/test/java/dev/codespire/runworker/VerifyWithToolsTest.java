package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A verify whose checks have tools: their images come first, and without them nothing of the verify is made. */
class VerifyWithToolsTest extends VerifyWorkerCase {

    private static final CheckImages.Resolved MADE = new CheckImages.Resolved(List.of("TEST-made-image"),
            new ImagePull(new RegistryCredential(CheckImagesCase.HOST, "TEST-robot", CheckImagesCase.SECRET), Set.of("TEST-made-image")));

    /** As the orchestrator sends it: only the field for new workers has the real limit. */
    private final RunCommand.VerifyWork withTools = command.withImages(List.of(CheckImagesCase.JDK)).forImageMakers();

    private Supplier<CheckImages.Resolved> answer = () -> MADE;

    private BooleanSupplier isWanted;

    private CheckImages.Resolved usedImages;

    private VerifyUnitSpec unit;

    @BeforeEach
    void makeImages() {
        worker.images = new CheckImages() {
            @Override
            Resolved resolve(RunCommand.VerifyWork asked, String agentImage, BooleanSupplier mayContinue) {
                isWanted = mayContinue;
                return answer.get();
            }
        };
        worker.successors = new HeldUnitSuccessors() {
            @Override
            VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun build, RunCommand.VerifyWork verify, CheckImages.Resolved images) {
                usedImages = images;
                return HeldBuildFixture.verifyUnitOf(verify);
            }
        };
        worker.successors.maxWallClockSeconds = 60;
        worker.runtime = new Runtime() {
            @Override
            public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
                unit = spec;
                return super.verifyHeld(run, key, spec, mayContinue);
            }
        };
    }

    private void ends(NoCheckImages.Why why) {
        answer = () -> {
            throw new NoCheckImages(why);
        };
    }

    @Test
    void theChecksRunInTheImagesThatWereMade() {
        execute(withTools);

        assertTrue(only().passed());
        assertEquals(MADE, usedImages);
        assertTrue(unit.timeout().compareTo(Duration.ofSeconds(60)) < 0, "the time for the images is taken from the limit");
    }

    @Test
    void anImageThatCannotBeMadeIsNeverTheAgentImage() {
        ends(NoCheckImages.Why.UNAVAILABLE);

        execute(withTools);

        assertEquals(WorkVerification.Outcome.UNVERIFIED, only().outcome());
        assertEquals("check_image_unavailable", only().reason());
        assertEquals(0, verifies, "no container was made");
    }

    @Test
    void theTimeToMakeTheImageIsTakenFromTheTimeLimit() {
        ends(NoCheckImages.Why.OUT_OF_TIME);

        execute(withTools);

        assertEquals("timed_out", only().reason());
        assertEquals(0, verifies);
    }

    /** The images were ready at the last moment: the checks could only time out. */
    @Test
    void withNoTimeLeftNothingIsMade() {
        answer = () -> {
            pause(Duration.ofMillis(300));
            return MADE;
        };

        execute(new RunCommand.VerifyWork(held.runId(), held.work(), attempt, HeldRunLauncherTest.HEAD, List.of("TEST-check"), 1)
                .withImages(List.of(CheckImagesCase.JDK)).forImageMakers());

        assertEquals("timed_out", only().reason());
        assertEquals(0, verifies);
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aBuildThatIsCancelledWhileItsImagesAreMadeIsNotChecked() {
        answer = () -> {
            assertTrue(isWanted.getAsBoolean());
            cancelled = true;
            assertFalse(isWanted.getAsBoolean(), "the work on the images is told");
            return MADE;
        };

        execute(withTools);

        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies, "an arm prepares with a credential before it asks for itself");
    }

    @Test
    void imagesThatNobodyWantsAnyMoreAreNoFaultOfTheImages() {
        ends(NoCheckImages.Why.NOT_WANTED);

        execute(withTools);

        assertEquals("verify_could_not_run", only().reason());
    }

    /** A limit that this worker never accepts is refused before it has worked for so long. */
    @Test
    void aLimitOverTheMaximumOfTheWorkerMakesNoImage() {
        worker.successors.maxWallClockSeconds = 59;
        answer = () -> {
            throw new AssertionError("no image may be made");
        };

        execute(withTools);

        assertEquals("verify_could_not_run", only().reason());
    }

    @Test
    void aVerifyWithoutToolsAsksForNoImage() {
        answer = () -> {
            throw new AssertionError("no image is needed");
        };
        worker.successors = new HeldUnitSuccessors() {
            @Override
            public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun build, RunCommand.VerifyWork verify) {
                return null;
            }
        };

        execute(command.withImages(List.of(CheckImage.AGENT)));

        assertTrue(only().passed());
    }
}
