package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

/** A finished build on a real daemon and a real store: it is sent, its unit goes, and it is used from the store. */
@QuarkusTest
class StoredBuildDeliveryIT extends StoredBuildCase {

    @Test
    void aBuildWithNothingHereIsPublishedOnce() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-permit");
        String branch = command.execution().branch();
        assertFalse(origin.hasBranch(branch));

        publish(command);

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class,
                store.find(command.runId()).orElseThrow().terminal());
        assertEquals("refs/heads/" + branch, finished.pushedRef());
        assertEquals(readyOf(command).head(), origin.commitOf(branch));
        assertEquals("1", origin.contentOf(branch, "TEST-build-count"));
        assertEquals(1, builds.get());
        assertEquals("", resources(command), "the publisher goes too");
    }

    @Test
    void aBuildWithNothingHereIsChecked() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-check");

        assertChecked(command, storeFor(command.runId()));

        assertEquals("", resources(command), "the check leaves nothing");
    }

    @Test
    void aBuildContinuesFromOneWithNothingHere() throws Exception {
        RunCommand.ExecuteWorkRun first = onlyInTheStore("stored-first");
        RunCommand.ExecuteWorkRun fresh = command("stored-next");
        RunCommand.ExecuteWorkRun next = new RunCommand.ExecuteWorkRun(
                fresh.execution().fromCheckpoint(first.runId(), readyOf(first).head()), fresh.work());

        execute(next.withStartStore(storeFor(next.runId())));

        assertNull(store.find(next.runId()).orElseThrow().terminal());
        assertEquals(HeldIn.disk(null).at(TwoHostsCase.HOST_A), readyOf(next).heldIn(), "it asked for no store of its own");
        control.onControl(verifiedTestPermit(next, readyOf(next)));
        assertEquals("2", origin.contentOf(next.execution().branch(), "TEST-build-count"));
    }
}
