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
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    private long now = Duration.ofSeconds(100).toNanos();

    private Duration preparation = Duration.ofMillis(2_375);

    private final Logger log = Logger.getLogger(HeldChecks.class.getName());

    private final List<LogRecord> warnings = new ArrayList<>();

    private final Handler listener = new Handler() {
        @Override
        public void publish(LogRecord entry) {
            if (entry.getLevel().intValue() == Level.WARNING.intValue()) warnings.add(entry);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @AfterEach
    void detach() {
        log.removeHandler(listener);
    }

    @BeforeEach
    void makeImages() {
        log.addHandler(listener);
        worker.nanoTime = () -> now;
        worker.images = new CheckImages() {
            @Override
            Resolved resolve(RunCommand.VerifyWork asked, String agentImage, BooleanSupplier mayContinue) {
                isWanted = mayContinue;
                now += preparation.toNanos();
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
        assertEquals(Duration.ofSeconds(60).minus(preparation), unit.timeout());
        assertTrue(warnings.isEmpty());
    }

    @Test
    void anImageThatCannotBeMadeIsNeverTheAgentImage() {
        ends(NoCheckImages.Why.UNAVAILABLE);

        execute(withTools);

        assertEquals(WorkVerification.Outcome.UNVERIFIED, only().outcome());
        assertEquals("check_image_unavailable", only().reason());
        assertEquals(0, verifies, "no container was made");
        assertTrue(warnings.isEmpty());
    }

    @Test
    void theTimeToMakeTheImageIsTakenFromTheTimeLimit() {
        preparation = Duration.ofMillis(60_125);
        ends(NoCheckImages.Why.OUT_OF_TIME);

        execute(withTools);

        assertImageTimeout("60.125");
    }

    @Test
    void lessThanASecondRemainsWhenTheImagesAreReady() {
        preparation = Duration.ofMillis(59_250);

        execute(withTools);

        assertImageTimeout("59.250");
    }

    @Test
    void theFinalWantedCheckUsesTheBudgetButIsOutsideTheReportedPreparationTime() {
        preparation = Duration.ofMillis(58_750);
        answer = () -> {
            worker.claims = new RunClaimStore() {
                @Override
                public boolean taken(String runId, String slot) {
                    now += Duration.ofMillis(500).toNanos();
                    return false;
                }
            };
            return MADE;
        };

        execute(withTools);

        assertTimeoutWarning("during the final ownership check after image preparation (58.750 seconds)");
    }

    private void assertImageTimeout(String seconds) {
        assertTimeoutWarning("due to image preparation (" + seconds + " seconds)");
    }

    private void assertTimeoutWarning(String detail) {
        assertEquals(WorkVerification.Outcome.UNVERIFIED, only().outcome());
        assertEquals("timed_out", only().reason());
        assertTrue(only().checks().isEmpty());
        assertEquals(0, verifies);
        assertEquals(1, warnings.size());
        LogRecord warning = warnings.getFirst();
        assertNull(warning.getThrown());
        // Allow only the run id and elapsed seconds, even when the images carry a registry login.
        assertEquals("verify for run " + held.runId() + " timed out " + detail,
                ExtLogRecord.wrap(warning).getFormattedMessage());
    }

    @Test
    void aBuildThatIsCancelledWhileItsImagesAreMadeIsNotChecked() {
        preparation = Duration.ofMillis(59_750);
        answer = () -> {
            assertTrue(isWanted.getAsBoolean());
            cancelled = true;
            assertFalse(isWanted.getAsBoolean(), "the work on the images is told");
            return MADE;
        };

        execute(withTools);

        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies, "an arm prepares with a credential before it asks for itself");
        assertTrue(warnings.isEmpty());
    }

    @Test
    void imagesThatNobodyWantsAnyMoreAreNoFaultOfTheImages() {
        ends(NoCheckImages.Why.NOT_WANTED);

        execute(withTools);

        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies);
        assertTrue(warnings.isEmpty());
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
