package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A finished build goes from its gate to a real S3 server. */
@Tag("kind")
class BuildStoreOnKindIT extends BuildStoreKindCase {

    @Test
    void aFinishedBuildIsInTheStoreAndItsLaunchKeepsTheDisk() {
        RunResult.RunWorkReady ready = launched(command(RUN), adds("TEST-new.txt"));

        assertEquals(HeldIn.store(STORE), ready.heldIn());
        OptionalLong size = calls.size(STORE, objectOf(RUN));
        assertTrue(size.isPresent() && size.getAsLong() > 0, "no object: " + size);
        assertEquals(Map.of(RUN, size.getAsLong()), confirmed);
        assertTrue(arm.checkpointReadable(unitOf(RUN)), "the worker frees it, once the ready is stored");
    }

    @Test
    void aStoreThatIsDownLeavesTheBuildReadyOnItsDisk() {
        String script = adds("TEST-new.txt");
        server.close();

        RunResult.RunWorkReady ready = launched(command(RUN), script);

        assertEquals(HeldIn.Kind.DISK, ready.heldIn().kind(), ready.toString());
        assertEquals("unreachable", ready.heldIn().why());
        assertTrue(confirmed.isEmpty());
        assertTrue(arm.checkpointReadable(unitOf(RUN)));
    }
}
