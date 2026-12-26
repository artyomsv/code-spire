package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.core.JsonProcessingException;
import dev.codespire.contract.command.MachineAccountCredential;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.objectstore.S3TestServer;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.k8s.KindRuntime;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.k8s.KubernetesRunRuntime;
import dev.codespire.runtime.k8s.StorePeer;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * Held builds with a real S3 server, on a cluster that enforces its policies: the real launcher, unit builder, clone and
 * gate, a git remote and a store beside the cluster, each opened by its own rule. Only the agent is a script and the tables
 * are in memory.
 */
abstract class BuildStoreKindCase {
    /** The Docker network of the cluster's node, which this machine reaches too. */
    private static final String NETWORK = "kind";
    static final UUID STORE = UUID.fromString("00000000-0000-4000-8000-000000000682");
    static final String RUN = ModelProxyUnitFixture.RUN_ID;
    static final String NEXT = "run::github:TEST-owner/app:TEST-next:1";
    static final String BRANCH = "spire/TEST-store";

    final ModelProxyUnitFixture fixture = new ModelProxyUnitFixture() { };
    final BuildStoreCalls calls = new BuildStoreCalls();
    /** The size of each object that a store confirmed, by its run. */
    final Map<String, Long> confirmed = new HashMap<>();
    /** The saved unit of each launch. */
    final Map<String, RunUnitSpec> saved = new HashMap<>();
    private final Map<String, HeldObject> objects = new HashMap<>();

    String namespace;
    private RunLauncher launcher;
    private StorePeer reachable;
    TestOrigin origin;
    S3TestServer server;
    KubernetesRunRuntime arm;

    @BeforeEach
    void aForgeAStoreAndANamespace() throws Exception {
        TestImages.buildOrigin();
        origin = TestOrigin.start(NETWORK);
        server = S3TestServer.start(NETWORK);
        namespace = KindRuntime.newNamespace("test-store");
        URI store = URI.create(server.endpoint());
        reachable = StorePeer.block(store.getHost() + "/32", store.getPort());
        arm = anotherArm();
        StoreConnection connection = server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS);
        calls.stores = new BuildStores() {
            @Override Optional<StoreConnection> find(UUID id) {
                return Optional.of(connection);
            }
        };
    }

    /** One more arm on the same namespace, as each run worker has one. */
    KubernetesRunRuntime anotherArm() {
        return KindRuntime.reaching(namespace, origin.address() + "/32", reachable);
    }

    /** The two containers go also when the cluster does not answer. Either is null when the setup stopped before it. */
    @AfterEach
    void removeThem() {
        try (TestOrigin forge = origin; S3TestServer store = server) {
            try {
                if (launcher != null) {
                    launcher.stopStreams();
                }
            } finally {
                for (String run : List.of(RUN, NEXT)) {
                    LiveSecrets.forget(run);
                    LiveSecrets.forget(run + WorkRunWorker.PUBLICATION_SECRETS);
                }
                KindRuntime.deleteNamespace(namespace);
            }
        }
    }

    RunHandle unitOf(String run) {
        return arm.discoverUnits().stream().filter(handle -> handle.runId().equals(run)).findFirst().orElseThrow();
    }

    /** What an agent does that adds one file. Its bundle starts at the base, as a real one does. */
    String adds(String file) {
        return "set -e; cd /workspace; echo TEST > " + file + "; git add " + file + ";"
                + " git -c user.name=TEST -c user.email=test@example.invalid commit -q -m TEST;"
                + " git bundle create /handoff/.1.tmp " + origin.baseCommit() + "..HEAD;"
                + " mv /handoff/.1.tmp /handoff/1.bundle; : > /handoff/DONE";
    }

    RunUnitBuilder builder() {
        RunUnitBuilder builder = fixture.proxying(CredentialProxyMode.ALL, EgressPolicy.Mode.ENFORCE);
        builder.publisherImage = "spire-publisher:TEST";
        builder.modelProxyImage = KindLaunchFixture.MODEL_PROXY_IMAGE;
        return builder;
    }

    RunResult.RunWorkReady launched(RunCommand.ExecuteWorkRun command, String script) {
        launcher = launcherOn(arm, script);
        RunResult result = launcher.launchHeld(command, new HeldBuildObserver(worker(), command),
                unit -> saved.put(command.runId(), unit));
        launcher.stopStreams();
        return assertInstanceOf(RunResult.RunWorkReady.class, result, result.toString());
    }

    /** The real launcher, whose agent is this script. Its caller stops its streams. */
    RunLauncher launcherOn(RunRuntime on, String script) {
        RunLauncher real = RunLauncherTest.launcher(new RunLauncherTest.FakeRuntime(), TestHarnessAdapter.running(script));
        real.runtime = KindLaunchFixture.holdingItsImages(on);
        real.builder = builder();
        return real;
    }

    RunCommand.ExecuteWorkRun command(String runId) {
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(runId, new RepoRef("TEST-owner", "app"),
                origin.remoteUri(), "main", origin.baseCommit(), BRANCH, "TEST instruction", "TEST-harness",
                "TEST-model", KindLaunchFixture.UNIT_IMAGE, List.of(), 300, scm(runId),
                fixture.encryption.encryptString(ModelProxyUnitFixture.HARNESS_KEY, RunCommand.harnessCredentialAad(runId)));
        return new RunCommand.ExecuteWorkRun(execution,
                new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)))
                .withStore(new SealedBuildStore(STORE, 1, "TEST-ciphertext"));
    }

    String scm(String runId) {
        try {
            return fixture.encryption.encryptString(ModelProxyUnitFixture.JSON.writeValueAsString(
                    new MachineAccountCredential(TestOrigin.USER, TestOrigin.SECRET)), RunCommand.scmCredentialAad(runId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the observer of a build asks its worker, with the tables in memory. */
    WorkRunWorker worker() {
        WorkRunWorker worker = new WorkRunWorker();
        worker.hand = new WorkInHand();
        worker.runtime = arm;
        worker.users = new HeldBuildUsers(); // This arm lists no checks, so it asks no database.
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
            @Override public boolean preserve(String id) { return true; }
            @Override public void release(String id) { }
        };
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                return true;
            }
        };
        worker.transcript = new RunTranscript() {
            @Override public void emit(RunEventRecord event, BiConsumer<Void, Throwable> onComplete) { }
        };
        worker.uploads = new KeptWorkUploads();
        worker.uploads.calls = calls;
        worker.uploads.objects = inMemory();
        worker.uploads.enterprise = new EnterpriseEnvironmentConfig() {
            @Override public EnterpriseEnvironment environment() {
                return EnterpriseEnvironment.NONE;
            }
        };
        worker.reads = reads();
        return worker;
    }

    StoredReads reads() {
        StoredReads reads = new StoredReads();
        reads.objects = inMemory();
        reads.calls = calls;
        reads.runtime = arm;
        reads.stored = new StoredBuilds();
        reads.stored.objects = reads.objects;
        reads.stored.calls = calls;
        return reads;
    }

    HeldUnitSuccessors successors() {
        RunUnitBuilder builder = builder();
        HeldUnitSuccessors successors = new HeldUnitSuccessors();
        successors.credentials = builder.credentials;
        successors.enterprise = builder.enterprise;
        successors.publisherImage = builder.publisherImage;
        successors.maxWallClockSeconds = builder.maxWallClockSeconds;
        successors.reads = reads();
        return successors;
    }

    static String objectOf(String run) {
        return RUN.equals(run) ? "TEST-build" : "TEST-next";
    }

    private HeldObjects inMemory() {
        return new HeldObjects() {
            @Override Optional<HeldObject> find(String run) {
                return Optional.of(objects.computeIfAbsent(run,
                        made -> new HeldObject(made, STORE, objectOf(made), KeptWorkCipher.newKey())));
            }

            @Override Optional<HeldObject.Place> confirmed(String run) {
                return confirmed.containsKey(run) ? Optional.of(new HeldObject.Place(STORE, objectOf(run))) : Optional.empty();
            }

            @Override boolean isOfAnotherArm(String run, RuntimeType asked) {
                return false;
            }

            @Override OptionalLong storedBytes(String run) {
                Long bytes = confirmed.get(run);
                return bytes == null ? OptionalLong.empty() : OptionalLong.of(bytes);
            }

            @Override boolean stored(String run, long bytes) {
                return confirmed.putIfAbsent(run, bytes) == null;
            }
        };
    }
}
