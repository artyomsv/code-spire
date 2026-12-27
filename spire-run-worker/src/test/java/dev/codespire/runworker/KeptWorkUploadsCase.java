package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunHandle;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** The uploads of a worker with a store that answers as a case says, and an arm that has a container for the upload. */
abstract class KeptWorkUploadsCase {
    static final String RUN = HeldRunLauncherTest.COMMAND.runId();
    static final String SIGNATURE = "TESTSIGNATURE0123456789abcdef";
    static final String LINK = "https://store.example.test/TEST/object?X-Amz-Signature=" + SIGNATURE;
    static final String DATA_KEY = "TEST-data-key-0123456789";

    static final String BUNDLE = "e".repeat(64);
    static final String PROVED =
            "{\"event\":\"store_bundle\",\"head\":\"" + HeldBuildFixture.HEAD + "\",\"sha256\":\"" + BUNDLE + "\"}";
    static final String STORED = "{\"event\":\"stored\",\"bytes\":4096}";

    static final RunCommand.ExecuteWorkRun FOR_THE_DISK = HeldRunLauncherTest.COMMAND.allowingEmpty();
    static final RunCommand.ExecuteWorkRun FOR_THE_STORE =
            FOR_THE_DISK.withStore(new SealedBuildStore(FakeStoredBuilds.STORE, 1, "TEST-ciphertext"));

    final HeldRunLauncherTest.HeldRuntime silent = new HeldRunLauncherTest.HeldRuntime();
    final KeptWorkUploads uploads = new KeptWorkUploads();
    final FakeStoredReads reads = new FakeStoredReads();

    /** The company's CA and proxy variables of this worker. */
    Map<String, String> deployment = Map.of();

    boolean isNamed = true;
    boolean linkFails;
    Duration linkLife;

    /** What the store says at each question; the last answer is repeated. Null is no answer. */
    List<OptionalLong> sizes = List.of(OptionalLong.empty());
    int asked;
    final List<Long> recorded = new ArrayList<>();
    boolean isRowWaiting = true;
    boolean isAbandoned;
    boolean stopsWhileAsking;

    RunRegistry registry = new RunRegistry();

    /** An arm that has a container for the upload. */
    static class SendingRuntime extends HeldRunLauncherTest.HeldRuntime {
        Map<String, String> environment;
        String says;
        boolean isBroken;

        SendingRuntime(String says) {
            this.says = says;
        }

        @Override public boolean storeKeptWork(RunHandle handle, Map<String, String> given, Consumer<String> lines) {
            environment = given;
            lifecycle.add("send");
            if (isBroken) {
                throw new IllegalStateException("TEST daemon refused " + given.get("SPIRE_STORE_PUT_URL"));
            }
            lines.accept(says);
            return true;
        }

        @Override public void park(RunHandle handle) {
            lifecycle.add("park");
        }
    }

    @BeforeEach
    void wire() {
        uploads.objects = rows();
        uploads.calls = store();
        uploads.pause = Duration.ZERO;
        uploads.enterprise = new EnterpriseEnvironmentConfig() {
            @Override public EnterpriseEnvironment environment() {
                return new EnterpriseEnvironment(List.of(), deployment);
            }
        };
    }

    /** The row of the build, and what is recorded there. */
    private HeldObjects rows() {
        return new HeldObjects() {
            @Override Optional<HeldObject> find(String runId) {
                return isNamed ? Optional.of(new HeldObject(runId, FakeStoredBuilds.STORE, "TEST-object", DATA_KEY))
                        : Optional.empty();
            }

            @Override boolean stored(String runId, long bytes) {
                recorded.add(bytes);
                return isRowWaiting;
            }
        };
    }

    private BuildStoreCalls store() {
        return new BuildStoreCalls() {
            @Override SignedLink writeLink(UUID storeId, String name, Duration life) {
                if (linkFails) {
                    throw new IllegalStateException("TEST no such store");
                }
                linkLife = life;
                return new SignedLink(URI.create(LINK), Instant.now().plus(life));
            }

            @Override OptionalLong size(UUID storeId, String name) {
                isAbandoned = stopsWhileAsking;
                OptionalLong size = sizes.get(Math.min(asked++, sizes.size() - 1));
                if (size == null) {
                    throw new IllegalStateException("TEST the store is down");
                }
                return size;
            }
        };
    }

    @AfterEach
    void forget() {
        LiveSecrets.forget(RUN);
    }

    HeldIn keep(HeldRunLauncherTest.HeldRuntime arm) {
        return keep(arm, PROVED);
    }

    /** @param said a line of the unit's own containers */
    HeldIn keep(HeldRunLauncherTest.HeldRuntime arm, String said) {
        StoreReport seen = new StoreReport();
        seen.accept(said);
        return uploads.keep(arm, kept(seen));
    }

    KeptWorkUploads.Kept kept(StoreReport seen) {
        return new KeptWorkUploads.Kept(new RunHandle(RUN, "TEST-unit"), ready(), seen, () -> isAbandoned);
    }

    static RunResult.RunWorkReady ready() {
        return HeldBuildFixture.ready(HeldRunLauncherTest.COMMAND);
    }

    /** Whether the item is stopped while its build runs: the first question, at the start of the unit, is before that. */
    boolean isRevoked;
    int timesAsked;

    RunResult launched(RunCommand.ExecuteWorkRun command, HeldRunLauncherTest.HeldRuntime arm, String checkpoint) {
        HeldRunLauncherTest build = new HeldRunLauncherTest();
        build.fixture();
        arm.publisherLines = List.of(checkpoint, PROVED.replace(HeldBuildFixture.HEAD, HeldRunLauncherTest.HEAD));
        build.launcher.runtime = arm;
        try {
            return build.launcher.launchHeld(command, new HeldBuildObserver(worker(arm), command), unit -> { });
        } finally {
            build.threads();
        }
    }

    /** A worker whose database and broker take everything. */
    private WorkRunWorker worker(HeldRunLauncherTest.HeldRuntime arm) {
        WorkRunWorker worker = new WorkRunWorker();
        worker.hand = new WorkInHand();
        worker.runtime = arm;
        worker.uploads = uploads;
        worker.reads = reads;
        worker.registry = registry;
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String id, String slot) {
                return false;
            }
        };
        worker.store = revocations();
        worker.leases = new WorkspaceLeases() {
            @Override public void recordUnit(String id, String unitId) { }
        };
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                return true;
            }
        };
        return worker;
    }

    private WorkRunStore revocations() {
        return new WorkRunStore() {
            @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) {
                return isRevoked && timesAsked++ > 0;
            }

            @Override public void recordUnit(String id, String unitId) { }
        };
    }
}
