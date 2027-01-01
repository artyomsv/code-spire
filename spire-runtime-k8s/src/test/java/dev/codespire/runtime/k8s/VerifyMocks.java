package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.runtime.CheckTail;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * A verify attempt on the fabric8 mock API server. No kubelet runs there: the test writes the statuses a kubelet would
 * write for the attempt's two pods, and says what their containers printed.
 */
final class VerifyMocks {
    static final String RUN = "TEST-run-verify";
    static final String NAMESPACE = HeldMocks.NAMESPACE;
    static final UUID ATTEMPT = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    static final UUID OTHER_ATTEMPT = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    static final String HEAD = "b".repeat(40);
    static final String PUBLISHER_IMAGE = "TEST-publisher:TEST";
    static final String AGENT_IMAGE = "TEST-agent:TEST";
    static final String CLONE_SECRET = "TEST-clone-secret";
    /** What the API server said of an attempt whose service account has no pull Secret. */
    static final AttemptPull PULL = new AttemptPull(new OwnerReferenceBuilder().withApiVersion("v1")
            .withKind("PersistentVolumeClaim").withName(VerifyNames.claim(RUN, ATTEMPT)).withUid("TEST-claim-uid").build(), List.of());
    private static final String PODS = "/api/v1/namespaces/" + NAMESPACE + "/pods/";
    private static final long WAIT_SECONDS = 90;

    private final KubernetesClient client;
    private final KubernetesMockServer server;
    final MockUnits units;

    VerifyMocks(KubernetesClient client, KubernetesMockServer server) {
        this.client = client;
        this.server = server;
        this.units = new MockUnits(client);
    }

    static VerifyUnitSpec spec(String... commands) {
        return spec(ATTEMPT, Duration.ofSeconds(60), commands);
    }

    /** As the run worker builds it: the publisher image prepares, and each command is one container of the agent image. */
    static VerifyUnitSpec spec(UUID attempt, Duration timeout, String... commands) {
        String volume = VerifyUnitSpec.VOLUME_PREFIX + attempt;
        List<ContainerSpec> checks = new ArrayList<>();
        for (String command : commands) {
            checks.add(check(AGENT_IMAGE, volume, command));
        }
        return new VerifyUnitSpec(RUN, attempt, prepare(PUBLISHER_IMAGE, volume), checks, EnterpriseEnvironment.NONE,
                4L << 30, 2_000_000_000L, 2L << 30, timeout);
    }

    static ContainerSpec prepare(String image, String volume) {
        return new ContainerSpec(image, List.of("spire-verify-prepare"), Map.of("SPIRE_CLONE_SECRET", CLONE_SECRET),
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"),
                        Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)));
    }

    static ContainerSpec check(String image, String volume, String command) {
        return new ContainerSpec(image, List.of(command), Map.of(),
                List.of(Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)), List.of("/bin/sh", "-c"));
    }

    static VerifyUnit unit(VerifyUnitSpec spec) {
        return new VerifyUnit(spec, MockUnits.shortConfig(), MockUnits.owner(RUN));
    }

    /** A verify by a runtime that was made after the build was parked, so nothing of the build is in its memory. */
    CompletableFuture<VerifyRun> verifying(VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        KubernetesRunRuntime runtime = units.runtime();
        return CompletableFuture.supplyAsync(
                () -> runtime.verifyHeld(MockUnits.handle(RUN), HeldMocks.BINDING, spec, mayContinue));
    }

    static VerifyRun resultOf(CompletableFuture<VerifyRun> verifying) {
        try {
            return verifying.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException noResult) {
            throw new AssertionError("the verify returned no result", noResult);
        }
    }

    static RuntimeException failureOf(CompletableFuture<VerifyRun> verifying) {
        ExecutionException failed = assertThrows(ExecutionException.class,
                () -> verifying.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return assertInstanceOf(RuntimeException.class, failed.getCause());
    }

    static String preparePod() {
        return VerifyNames.preparePod(RUN, ATTEMPT);
    }

    static String checksPod() {
        return VerifyNames.checksPod(RUN, ATTEMPT);
    }

    static String webPod() {
        return VerifyNames.webPod(RUN, ATTEMPT);
    }

    /** The attempt's web proxy as a kubelet reports it once its startup probe passed. */
    void webListens() {
        units.setStatus(webPod(), new MockUnits.Status("Running", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.started(WebPod.WEB_PROXY))));
    }

    /** The web proxy's container runs, and its startup probe has not passed: it does not listen yet. */
    void webRunsAndDoesNotListen() {
        ContainerStatus proxy = new ContainerStatusBuilder().withName(WebPod.WEB_PROXY).withStarted(false)
                .withNewState().withNewRunning().endRunning().endState().build();
        units.setStatus(webPod(), new MockUnits.Status("Running", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(proxy)));
    }

    Secret webSecret() {
        return client.secrets().inNamespace(NAMESPACE).withName(VerifyNames.webSecret(RUN, ATTEMPT)).get();
    }

    // ---- a stand-in kubelet ----

    void preparePrints(String log) {
        server.expect().get().withPath(PODS + preparePod() + "/log?pretty=false&container=" + VerifyNames.PREPARE
                + "&limitBytes=" + FinishedLog.MAX_LOG_BYTES).andReturn(200, log).always();
    }

    /** What the API server answers when the arm asks for the last lines of a check. */
    void checkPrints(int index, String log) {
        server.expect().get().withPath(PODS + checksPod() + "/log?pretty=false&container=" + VerifyNames.check(index)
                + "&tailLines=" + CheckTail.LINES).andReturn(200, log).always();
    }

    void prepareEnds(int exit) {
        units.setStatus(preparePod(), new MockUnits.Status(exit == 0 ? "Succeeded" : "Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(VerifyNames.PREPARE, exit))));
    }

    /** The prepare container reports the head and exits 0. */
    void prepares(String head) {
        preparePrints("{\"event\":\"prepared\",\"head\":\"" + head + "\"}\n");
        prepareEnds(0);
    }

    /** A pod's phase and the reason beside it. */
    record Phase(String phase, String reason) {
        static final Phase RUNNING = new Phase("Running", null);
        static final Phase SUCCEEDED = new Phase("Succeeded", null);
        static final Phase FAILED = new Phase("Failed", null);
        static final Phase PAST_ITS_DEADLINE = new Phase("Failed", UnitOutcome.DEADLINE_EXCEEDED);
    }

    /** The checks pod as a kubelet reports it: its seal passed, and every check but the last is an init container. */
    void checksAre(Phase phase, ContainerStatus... checks) {
        List<ContainerStatus> inits = new ArrayList<>();
        inits.add(MockUnits.ended(PodSupport.SEAL, 0));
        inits.addAll(List.of(checks).subList(0, checks.length - 1));
        units.setStatus(checksPod(), new MockUnits.Status(phase.phase(), phase.reason(), inits,
                List.of(checks[checks.length - 1])));
    }

    static ContainerStatus exited(int index, int exit) {
        return MockUnits.ended(VerifyNames.check(index), exit);
    }

    static ContainerStatus running(int index) {
        return MockUnits.started(VerifyNames.check(index));
    }

    static ContainerStatus notYet(int index) {
        return MockUnits.waiting(VerifyNames.check(index), "PodInitializing");
    }

    void seedSecret(VerifyUnitSpec spec) {
        client.secrets().inNamespace(NAMESPACE).resource(VerifyPods.secret(unit(spec))).create();
    }

    // ---- what is in the namespace ----

    Pod pod(String name) {
        return client.pods().inNamespace(NAMESPACE).withName(name).get();
    }

    Secret secret() {
        return secret(ATTEMPT);
    }

    Secret secret(UUID attempt) {
        return client.secrets().inNamespace(NAMESPACE).withName(VerifyNames.secret(RUN, attempt)).get();
    }

    /** Every object the verify attempts of the run left, by kind and name; the Secrets are looked up by name. */
    List<String> left() {
        List<String> names = new ArrayList<>();
        for (HasMetadata object : new VerifyObjects(client, NAMESPACE).listed(RUN, null)) {
            names.add(object.getKind() + "/" + object.getMetadata().getName());
        }
        for (UUID attempt : List.of(ATTEMPT, OTHER_ATTEMPT)) {
            for (String secret : VerifySecrets.of(RUN, VerifyNames.attempt(attempt))) {
                if (client.secrets().inNamespace(NAMESPACE).withName(secret).get() != null) {
                    names.add("Secret/" + secret);
                }
            }
        }
        Collections.sort(names);
        return names;
    }

    /**
     * The claim, both pods and both policies of one attempt, made with the arm's own builders: what a worker that died
     * mid-verify leaves. Not the Secret, which the arm deletes before the checks run ({@link #seedSecret}).
     */
    void seedAttempt(VerifyUnitSpec spec) {
        VerifyUnit unit = unit(spec);
        VerifyPods pods = new VerifyPods(new HeldMocks(client).disk());
        client.persistentVolumeClaims().inNamespace(NAMESPACE).resource(VerifyPods.claim(unit)).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(VerifyPolicies.prepare(unit)).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(VerifyPolicies.checks(unit)).create();
        client.pods().inNamespace(NAMESPACE).resource(pods.prepare(unit, 60)).create();
        client.pods().inNamespace(NAMESPACE).resource(pods.checks(unit, 60)).create();
    }
}
