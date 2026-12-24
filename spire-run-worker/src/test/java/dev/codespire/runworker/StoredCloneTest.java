package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The unit that is started for a build that continues another one from the build store. */
class StoredCloneTest extends StoredReadsCase {
    @Test
    void aCloneReadsTheStoreInsteadOfTheOtherBuildsDisk() {
        RunUnitSpec saved = from(RUN);

        RunUnitSpec started = reads.started(saved);

        Map<String, String> environment = started.init().environment();
        assertEquals(RUN, environment.get("SPIRE_STORE_RUN"), "the run that made the object, not the one that reads it");
        assertEquals("/tmp/spire-checkpoint", environment.get("SPIRE_CHECKPOINT_DIR"));
        assertEquals("TEST-head", environment.get("SPIRE_CHECKPOINT_HEAD"));
        assertEquals("10.0.0.5", environment.get("SPIRE_STORE_ADDRESS"));
        assertEquals(List.of(Mount.writable("workspace", "/workspace")), started.init().mounts());
        assertEquals(saved.agent(), started.agent());
        assertEquals(saved.publisher(), started.publisher());
        assertTrue(LiveSecrets.holds(RUN + ":store"));
    }

    /** The proxy of the clone lets only these hosts through: the forge must stay, and the store is asked by name with TLS. */
    @Test
    void theCloneMayReachTheForgeAndTheStore() {
        assertEquals(Set.of("forge.example.test", "test-store.example"), reads.started(from(RUN)).fetchHosts());
        host = "https://test-bucket.test-store.example:9000";
        assertEquals(Set.of("forge.example.test", "test-bucket.test-store.example"), reads.started(from(RUN)).fetchHosts());
        host = "http://test-store.example:9000";
        arm.isOnDisk = false;
        assertEquals(Set.of("forge.example.test", "10.0.0.5"), reads.started(from(RUN)).fetchHosts());
    }

    @Test
    void aUnitThatNamesNoForgeHostStaysOneThatNamesNone() {
        assertEquals(Set.of(), reads.started(from(RUN).withFetchHosts(Set.of())).fetchHosts());
    }

    @Test
    void aUnitThatReadsNoStoreIsTheSavedOne() {
        RunUnitSpec fromTheBase = from(null);
        assertSame(fromTheBase, reads.started(fromTheBase));
        isConfirmed = false;
        RunUnitSpec fromTheDisk = from(RUN);
        assertSame(fromTheDisk, reads.started(fromTheDisk));
    }

    /** Its own worker may be at work on it, and a link is a secret that nobody here needs then. */
    @Test
    void noLinkIsMadeForABuildThatAnotherArmHolds() {
        isForeign = true;

        UnitNotStartedException refused = assertThrows(UnitNotStartedException.class, () -> reads.started(from(RUN)));

        assertEquals(CheckpointStart.OF_ANOTHER_ARM, refused.detail());
        assertNull(life, "no link was signed");
    }

    @Test
    void aStoreWhoseNameLeadsNowhereStartsNoClone() {
        reads.stored.addresses = new StoreAddressCheck(name -> {
            throw new UnknownHostException(name);
        });

        UnitNotStartedException refused = assertThrows(UnitNotStartedException.class, () -> reads.started(from(RUN)));

        assertEquals("the build store's link could not be made (unreachable)", refused.detail());
        assertFalse(refused.imageProblem());
    }
}
