package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a worker may still do with a check that is not its own any more, or not yet, and what of it stays out of the log. */
class CheckOwnerTest extends VerifyWorkerCase {

    /** An arm asks this before it makes its first object, so a worker that was taken for dead makes none. */
    @Test void aCheckThatAnotherWorkerTookOverDoesNotGoOn() {
        List<Boolean> asked = new ArrayList<>();
        duringChecks = () -> {
            asked.add(mayGoOn.getAsBoolean());
            isMine = false;
            asked.add(mayGoOn.getAsBoolean());
        };
        execute(command);
        assertEquals(List.of(true, false), asked);
        assertEquals(List.of(), finished, "the other worker answers for it");
        assertEquals(List.of(), cleaned, "and records its removal");
    }

    /** The worker that checks is often not the one that built, and only that one held the build's credentials. */
    @Test void theCredentialOfACheckIsScrubbedAndForgotten() {
        String key = held.runId() + WorkVerifyWorker.CHECK_SECRETS + attempt;
        List<String> logged = new ArrayList<>();
        duringChecks = () -> logged.add(LiveSecrets.clean("TEST said TEST-held-secret-0123456789"));
        verifyThrows = true;
        execute(command);
        assertEquals(1, logged.size());
        assertFalse(logged.getFirst().contains("TEST-held-secret-0123456789"), logged.getFirst());
        assertFalse(LiveSecrets.holds(key));
    }

    @Test void aStoppingWorkerTakesNoCheckOver() {
        running.put(attempt, command);
        worker.registry.stop();
        worker.recover();
        assertEquals(List.of(), takenOver);
        assertEquals(List.of(), finished);
    }

    /** Its own checks could fill the whole list, and the check of a dead worker would never be seen. */
    @Test void theChecksInHandAreNotAskedFor() {
        duringChecks = worker::recover;
        execute(command);
        assertEquals(List.of(Set.of(attempt)), askedWithout);
        worker.recover();
        assertEquals(List.of(Set.of(attempt), Set.of()), askedWithout);
    }
}
