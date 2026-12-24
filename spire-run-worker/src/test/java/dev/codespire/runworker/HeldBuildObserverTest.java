package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.codespire.contract.event.RunResult;
import org.junit.jupiter.api.Test;

/** A build goes through the real observer here, and only the answer about its earlier build is a stand-in. */
class HeldBuildObserverTest extends KeptWorkUploadsCase {

    /** Else a build that starts from a stored one mounts a disk that is gone. */
    @Test
    void theArmGetsTheUnitThatReadsTheStoreAndNotTheSavedOne() {
        reads.startedFrom = HeldBuildFixture.unit(RUN);

        RunResult result = launched(FOR_THE_DISK, silent, HeldRunLauncherTest.CHECKPOINT);

        assertInstanceOf(RunResult.RunWorkReady.class, result, result.toString());
        assertSame(reads.startedFrom, silent.created);
    }
}
