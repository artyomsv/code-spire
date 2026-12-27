package dev.codespire.runworker;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.RuntimeType;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** A store and an arm that answer as a case says. Every address, key and signature is a placeholder. */
abstract class StoredReadsCase {
    static final String RUN = "TEST-run-held";
    static final String NEXT = "TEST-run-next";
    static final String SIGNATURE = "TESTSIGNATURE0123456789abcdef";
    static final String DATA_KEY = "TEST-data-key-0123456789";
    static final Duration LIMIT = Duration.ofSeconds(60);
    static final long SIZE = 4096;

    /** An arm that frees disks, with a disk that a case takes away. */
    static final class Arm extends HeldRunLauncherTest.HeldRuntime {
        boolean canDrop = true;
        boolean isOnDisk = true;
        boolean isSilent;
        /** False for an arm whose unit goes with its work, and which keeps no mark of a publication. */
        boolean isUnitKept = true;
        /** What a clone reads may be there when the ended containers are not. */
        boolean isWhole = true;
        int asked;

        @Override public boolean unitOutlivesItsWork() {
            return isUnitKept;
        }

        @Override public boolean isWholeOnDisk(RunHandle handle) {
            return checkpointReadable(handle) && isWhole;
        }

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

        /** Null leaves what the arm says by default. */
        Duration storedPublishWindow;

        @Override public Duration storedPublishWindow() {
            return storedPublishWindow == null ? super.storedPublishWindow() : storedPublishWindow;
        }

        /** Null leaves what the arm says by default. */
        Duration fetchWindow;

        @Override public Duration fetchWindow() {
            return fetchWindow == null ? super.fetchWindow() : fetchWindow;
        }
    }

    final Arm arm = new Arm();
    final StoredReads reads = new StoredReads();
    boolean isConfirmed = true;
    /** Whether another arm holds the build. */
    boolean isForeign;
    StoreAnswer answer = StoreAnswer.THERE;
    long sizeNow = SIZE;
    String host = "https://test-store.example";
    RuntimeException linkFailure;
    Duration life;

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

            @Override boolean isOfAnotherArm(String runId, RuntimeType asked) {
                return isForeign;
            }

            @Override OptionalLong storedBytes(String runId) {
                return OptionalLong.of(SIZE);
            }
        };
        reads.calls = new BuildStoreCalls() {
            @Override OptionalLong size(UUID storeId, String name) {
                if (answer == StoreAnswer.NO_ANSWER) {
                    throw new ObjectStoreException(StoreFault.UNREACHABLE);
                }
                return answer == StoreAnswer.THERE ? OptionalLong.of(sizeNow) : OptionalLong.empty();
            }

            @Override boolean isPlain(UUID storeId) {
                return host.startsWith("http://");
            }

            @Override SignedLink readLink(UUID storeId, String name, Duration given) {
                if (linkFailure != null) {
                    throw linkFailure;
                }
                life = given;
                return new SignedLink(URI.create(host + "/TEST/object?X-Amz-Signature=" + SIGNATURE), Instant.now().plus(given));
            }
        };
        reads.stored = new StoredBuilds();
        reads.stored.objects = reads.objects;
        reads.stored.calls = reads.calls;
        reads.stored.addresses = new StoreAddressCheck(name -> new InetAddress[] {InetAddress.ofLiteral("10.0.0.5")});
    }

    @AfterEach
    void forget() {
        LiveSecrets.forget(RUN);
    }

    Optional<Map<String, String>> read() {
        return reads.forCheck(RUN, LIMIT);
    }

    static RunUnitSpec from(String previous) {
        RunUnitSpec unit = HeldBuildFixture.unit(NEXT);
        List<Mount> mounts = previous == null ? List.of(Mount.writable("workspace", "/workspace"))
                : List.of(Mount.writable("workspace", "/workspace"), Mount.ofRun(previous, "handoff", "/checkpoint"));
        return unit.withInit(new ContainerSpec("TEST-image", List.of("spire-clone"),
                Map.of("SPIRE_CHECKPOINT_DIR", "/checkpoint", "SPIRE_CHECKPOINT_HEAD", "TEST-head"), mounts))
                .withFetchHosts(Set.of("forge.example.test"));
    }
}
