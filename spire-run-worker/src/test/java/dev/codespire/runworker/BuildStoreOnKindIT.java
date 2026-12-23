package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.objectstore.S3TestServer;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.k8s.KindRuntime;
import dev.codespire.runtime.k8s.KubernetesRunRuntime;
import dev.codespire.runtime.k8s.StorePeer;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A finished build goes from its gate to a real S3 server, on a cluster that enforces its policies: the real launcher, unit
 * builder, clone and gate, a git remote and a store beside the cluster, each opened by its own rule. Only the agent is a
 * script and the tables are in memory.
 */
@Tag("kind")
class BuildStoreOnKindIT {
    /** The Docker network of the cluster's node, which this machine reaches too. */
    private static final String NETWORK = "kind";
    private static final UUID STORE = UUID.fromString("00000000-0000-4000-8000-000000000682");
    private static final String OBJECT = "TEST-build";
    private static final String COMMITS_ONE_FILE = "set -e; cd /workspace; base=$(git rev-parse HEAD);"
            + " echo TEST > TEST-new.txt; git add TEST-new.txt;"
            + " git -c user.name=TEST -c user.email=test@example.invalid commit -q -m TEST;"
            + " git bundle create /handoff/.1.tmp \"$base..HEAD\"; mv /handoff/.1.tmp /handoff/1.bundle; : > /handoff/DONE";

    private final ModelProxyUnitFixture fixture = new ModelProxyUnitFixture() { };
    private final RunLauncher launcher =
            RunLauncherTest.launcher(new RunLauncherTest.FakeRuntime(), TestHarnessAdapter.running(COMMITS_ONE_FILE));
    private final BuildStoreCalls calls = new BuildStoreCalls();
    private final List<Long> confirmed = new ArrayList<>();

    private String namespace;
    private TestOrigin origin;
    private S3TestServer server;
    private KubernetesRunRuntime arm;

    @BeforeEach
    void aForgeAStoreAndANamespace() throws Exception {
        TestImages.buildOrigin();
        origin = TestOrigin.start(NETWORK);
        server = S3TestServer.start(NETWORK);
        namespace = KindRuntime.newNamespace("test-store");
        URI store = URI.create(server.endpoint());
        arm = KindRuntime.reaching(namespace, origin.address() + "/32",
                StorePeer.block(store.getHost() + "/32", store.getPort()));
        StoreConnection connection = server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS);
        calls.stores = new BuildStores() {
            @Override Optional<StoreConnection> find(UUID id) {
                return Optional.of(connection);
            }
        };
    }

    /** The two containers go also when the cluster does not answer. Either is null when the setup stopped before it. */
    @AfterEach
    void removeThem() {
        try (TestOrigin forge = origin; S3TestServer store = server) {
            try {
                launcher.stopStreams();
            } finally {
                LiveSecrets.forget(ModelProxyUnitFixture.RUN_ID);
                KindRuntime.deleteNamespace(namespace);
            }
        }
    }

    @Test
    void aFinishedBuildIsInTheStoreAndStillOnItsDisk() {
        RunResult.RunWorkReady ready = launched();

        assertEquals(HeldIn.store(STORE), ready.heldIn());
        OptionalLong size = calls.size(STORE, OBJECT);
        assertTrue(size.isPresent() && size.getAsLong() > 0, "no object: " + size);
        assertEquals(List.of(size.getAsLong()), confirmed);
        assertTrue(arm.checkpointReadable(unit()), "this step keeps the disk");
    }

    @Test
    void aStoreThatIsDownLeavesTheBuildReadyOnItsDisk() {
        server.close();

        RunResult.RunWorkReady ready = launched();

        assertEquals(HeldIn.Kind.DISK, ready.heldIn().kind(), ready.toString());
        assertEquals("unreachable", ready.heldIn().why());
        assertTrue(confirmed.isEmpty());
        assertTrue(arm.checkpointReadable(unit()));
    }

    private RunHandle unit() {
        return arm.discoverUnits().stream().filter(handle -> handle.runId().equals(ModelProxyUnitFixture.RUN_ID))
                .findFirst().orElseThrow();
    }

    private RunResult.RunWorkReady launched() {
        launcher.runtime = KindLaunchFixture.holdingItsImages(arm);
        launcher.builder = fixture.proxying(CredentialProxyMode.ALL, EgressPolicy.Mode.ENFORCE);
        launcher.builder.publisherImage = "spire-publisher:TEST";
        launcher.builder.modelProxyImage = KindLaunchFixture.MODEL_PROXY_IMAGE;
        RunCommand.ExecuteWorkRun command = command();
        RunResult result = launcher.launchHeld(command, new HeldBuildObserver(worker(), command), unit -> { });
        return assertInstanceOf(RunResult.RunWorkReady.class, result, result.toString());
    }

    private RunCommand.ExecuteWorkRun command() {
        String runId = ModelProxyUnitFixture.RUN_ID;
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(runId, new RepoRef("TEST-owner", "app"),
                origin.remoteUri(), "main", origin.baseCommit(), "spire/TEST-store", "TEST instruction", "TEST-harness",
                "TEST-model", KindLaunchFixture.UNIT_IMAGE, List.of(), 300,
                fixture.packedScm(TestOrigin.USER, TestOrigin.SECRET),
                fixture.encryption.encryptString(ModelProxyUnitFixture.HARNESS_KEY, RunCommand.harnessCredentialAad(runId)));
        return new RunCommand.ExecuteWorkRun(execution,
                new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)))
                .withStore(new SealedBuildStore(STORE, 1, "TEST-ciphertext"));
    }

    /** What the observer of a build asks its worker, with the tables in memory. */
    private WorkRunWorker worker() {
        WorkRunWorker worker = new WorkRunWorker();
        worker.runtime = launcher.runtime;
        worker.registry = new RunRegistry();
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String id, String slot) {
                return false;
            }
        };
        worker.store = new WorkRunStore() {
            @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) {
                return false;
            }

            @Override public void recordUnit(String id, String unitId) { }
        };
        worker.leases = new WorkspaceLeases() {
            @Override public void recordUnit(String id, String unitId) { }
        };
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                return true;
            }
        };
        worker.transcript = new RunTranscript() {
            @Override public void emit(RunEventRecord event, BiConsumer<Void, Throwable> onComplete) { }
        };
        worker.uploads = uploads();
        worker.reads = new FakeStoredReads();
        return worker;
    }

    private KeptWorkUploads uploads() {
        HeldObject object = new HeldObject(ModelProxyUnitFixture.RUN_ID, STORE, OBJECT, KeptWorkCipher.newKey());
        KeptWorkUploads uploads = new KeptWorkUploads();
        uploads.calls = calls;
        uploads.objects = new HeldObjects() {
            @Override Optional<HeldObject> find(String runId) {
                return Optional.of(object);
            }

            @Override boolean stored(String runId, long bytes) {
                return confirmed.add(bytes);
            }
        };
        return uploads;
    }
}
