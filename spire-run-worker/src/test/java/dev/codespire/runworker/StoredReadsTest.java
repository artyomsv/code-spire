package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which copy of a finished build a reader gets. Every address, key and signature is a placeholder. */
class StoredReadsTest {
    private static final String RUN = "TEST-run-held";
    private static final String NEXT = "TEST-run-next";
    private static final String SIGNATURE = "TESTSIGNATURE0123456789abcdef";
    private static final String DATA_KEY = "TEST-data-key-0123456789";
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** An arm that frees disks, with a disk that a case takes away. */
    private static final class Arm extends HeldRunLauncherTest.HeldRuntime {
        boolean canDrop = true;
        boolean isOnDisk = true;
        boolean isSilent;
        int asked;

        @Override public boolean dropsKeptWork() {
            return canDrop;
        }

        @Override public boolean checkpointReadable(RunHandle handle) {
            asked++;
            if (isSilent) {
                throw new RuntimeCallFailedException("TEST the arm gives no answer");
            }
            return RUN.equals(handle.runId()) && isOnDisk;
        }

        @Override public Duration unitHoldWindow() {
            return Duration.ofSeconds(900);
        }

        @Override public Duration publishWindow() {
            return Duration.ofSeconds(500);
        }
    }

    private final Arm arm = new Arm();
    private final StoredReads reads = new StoredReads();
    private boolean isConfirmed = true;
    private StoreAnswer answer = StoreAnswer.THERE;
    private String host = "https://test-store.example";
    private RuntimeException linkFailure;
    private Duration life;
    private boolean isScrubbedAtTheLink;

    @BeforeEach
    void wire() {
        reads.runtime = arm;
        reads.objects = new HeldObjects() {
            @Override Optional<HeldObject.Place> confirmed(String runId) {
                return isConfirmed ? Optional.of(new HeldObject.Place(FakeStoredBuilds.STORE, "TEST-object")) : Optional.empty();
            }

            @Override Optional<HeldObject> find(String runId) {
                return Optional.of(new HeldObject(runId, FakeStoredBuilds.STORE, "TEST-object", DATA_KEY));
            }
        };
        reads.calls = new BuildStoreCalls() {
            @Override StoreAnswer ask(UUID storeId, String name) {
                return answer;
            }

            @Override SignedLink readLink(UUID storeId, String name, Duration given) {
                if (linkFailure != null) {
                    throw linkFailure;
                }
                life = given;
                return new SignedLink(URI.create(host + "/TEST/object?X-Amz-Signature=" + SIGNATURE), Instant.now().plus(given));
            }
        };
        reads.addresses = new StoreAddressCheck(name -> new InetAddress[] {InetAddress.ofLiteral("10.0.0.5")});
    }

    @AfterEach
    void forget() {
        LiveSecrets.forget(RUN);
    }

    private Optional<Map<String, String>> read() {
        return reads.forCheck(RUN, LIMIT);
    }

    private static RunUnitSpec from(String previous) {
        RunUnitSpec unit = HeldBuildFixture.unit(NEXT);
        List<Mount> mounts = previous == null ? List.of(Mount.writable("workspace", "/workspace"))
                : List.of(Mount.writable("workspace", "/workspace"), Mount.ofRun(previous, "handoff", "/checkpoint"));
        return unit.withInit(new ContainerSpec("TEST-image", List.of("spire-clone"),
                Map.of("SPIRE_CHECKPOINT_DIR", "/checkpoint", "SPIRE_CHECKPOINT_HEAD", "TEST-head"), mounts))
                .withFetchHosts(Set.of("forge.example.test"));
    }

    // ---- which copy

    @Test
    void aBuildThatNoStoreConfirmedIsReadFromItsDiskWithoutAQuestion() {
        isConfirmed = false;

        assertEquals(Optional.empty(), read());
        assertEquals(0, arm.asked, "the reader finds a lost disk itself, as before");
        arm.isSilent = true;
        assertEquals(Optional.empty(), read());
    }

    /** A disk on a node that is gone still looks readable, and a pod would wait for it. */
    @Test
    void aStoreThatHasTheBuildIsReadAndTheDiskIsNotLookedAt() {
        assertTrue(read().isPresent());

        assertEquals(0, arm.asked);
    }

    @Test
    void aStoreThatDoesNotHelpLeavesTheDisk() {
        for (StoreAnswer other : List.of(StoreAnswer.NO_ANSWER, StoreAnswer.MISSING)) {
            answer = other;

            assertEquals(Optional.empty(), read(), other.name());
        }
        assertEquals(2, arm.asked);
    }

    /** Then the container itself says whether the object is gone or the store is only silent. */
    @Test
    void withNeitherCopyInSightTheStoreIsRead() {
        for (StoreAnswer other : List.of(StoreAnswer.NO_ANSWER, StoreAnswer.MISSING)) {
            answer = other;
            arm.isSilent = false;
            arm.isOnDisk = false;
            assertTrue(read().isPresent(), other.name());

            arm.isSilent = true;
            assertTrue(read().isPresent(), other.name());
        }
    }

    @Test
    void anArmThatKeepsItsDisksReadsNoStore() {
        arm.canDrop = false;

        assertEquals(Optional.empty(), read());
    }

    // ---- what a reader gets

    @Test
    void aReaderGetsOneLinkAndTheKeyAndTheyAreScrubbedFromTheLog() {
        Map<String, String> environment = read().orElseThrow();

        assertEquals(Set.of("SPIRE_STORE_GET_URL", "SPIRE_STORE_KEY", "SPIRE_STORE_RUN", "SPIRE_STORE_BUDGET_SECONDS"),
                environment.keySet());
        assertEquals(RUN, environment.get("SPIRE_STORE_RUN"));
        String line = LiveSecrets.clean("TEST " + environment.get("SPIRE_STORE_GET_URL") + " " + SIGNATURE + " " + DATA_KEY);
        assertFalse(line.contains(SIGNATURE), line);
        assertFalse(line.contains(DATA_KEY), line);
    }

    @Test
    void eachReaderHasItsOwnTimes() {
        assertEquals("30", read().orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"), "half of the check's own limit");
        assertEquals(Duration.ofSeconds(360), life);
        assertEquals("600", reads.forCheck(RUN, Duration.ofHours(1)).orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"));

        assertEquals("120", reads.forPublisher(RUN, Instant.now().plusSeconds(1000)).orElseThrow()
                .get("SPIRE_STORE_BUDGET_SECONDS"));
        assertTrue(life.toSeconds() > 1400 && life.toSeconds() <= 1501, life.toString());
        assertEquals("1", reads.forPublisher(RUN, Instant.EPOCH).orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"));
        assertEquals(Duration.ofSeconds(501), life, "a permit that is over may still be observed");

        assertEquals("240", reads.started(from(RUN)).init().environment().get("SPIRE_STORE_BUDGET_SECONDS"));
        assertEquals(Duration.ofSeconds(901), life);
    }

    @Test
    void aLinkThatCannotBeMadeNamesNoAddress() {
        for (RuntimeException failure : List.of(new ObjectStoreException(StoreFault.TLS),
                new IllegalStateException("TEST https://test-store.example/TEST?X-Amz-Signature=" + SIGNATURE))) {
            linkFailure = failure;

            UnitNotStartedException refused = assertThrows(UnitNotStartedException.class, this::read);

            assertFalse(refused.detail().contains("example"), refused.detail());
            assertNull(refused.getCause());
        }
        linkFailure = new ObjectStoreException(StoreFault.TLS);
        assertEquals("the build store's link could not be made (tls)",
                assertThrows(UnitNotStartedException.class, this::read).detail());
    }

    // ---- a clone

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

    @Test
    void aStoreWhoseNameLeadsNowhereStartsNoClone() {
        reads.addresses = new StoreAddressCheck(name -> {
            throw new UnknownHostException(name);
        });

        UnitNotStartedException refused = assertThrows(UnitNotStartedException.class, () -> reads.started(from(RUN)));

        assertEquals("the build store's link could not be made (unreachable)", refused.detail());
        assertFalse(refused.imageProblem());
    }
}
