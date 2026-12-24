package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The last step of a recovery pass: the disks of the builds that a build store has. */
class StoredWorkPassTest {

    private static final String TEXT = "TEST-text-of-the-database";

    private static final class FreeingArm extends HeldRunLauncherTest.HeldRuntime {
        @Override
        public boolean dropsKeptWork() {
            return true;
        }
    }

    /** The scheduler would log what is thrown here, with its text. */
    @Test
    void aListThatCannotBeReadEndsNoPassAndKeepsItsTextOutOfTheLog() {
        WorkRunWorker worker = new WorkRunWorker();
        worker.stored = new FakeStoredBuilds() {
            @Override
            List<String> owedDrops() {
                throw new IllegalStateException(TEXT);
            }
        };

        String logged = LoggedText.of(WorkRunWorker.class, () -> new StoredWork(worker).dropFromDisk(new FreeingArm()));

        assertTrue(logged.contains("could not be read"), logged);
        assertFalse(logged.contains(TEXT), logged);
    }
}
