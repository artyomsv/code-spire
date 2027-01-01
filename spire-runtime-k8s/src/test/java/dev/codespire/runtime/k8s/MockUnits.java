package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Units on the fabric8 mock API server, for the lifecycle tests. No kubelet runs there: a unit is seeded with the
 * arm's own builders, and the test writes the pod statuses a kubelet would.
 */
final class MockUnits {

    static final String NAMESPACE = PodFixtures.CONFIG.namespace();

    private static final Duration WAIT_FOR_POD = Duration.ofSeconds(20);

    private final KubernetesClient client;

    MockUnits(KubernetesClient client) {
        this.client = client;
    }

    /** Short waits, as in UnitStartMappingTest: 2 s for the proxies, and for the agent 2 + 1 + 1 s. */
    static KubernetesRuntimeConfig shortConfig() {
        return shortConfig(Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    static KubernetesRuntimeConfig shortConfig(Duration sealDeadline, Duration unitStartTimeout) {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(),
                base.egressImage(), base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(),
                base.dnsLabels(), base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(),
                base.sealTimeout(), sealDeadline, unitStartTimeout, Duration.ofSeconds(1),
                base.agentRequestCpu(), base.agentRequestMemory(), base.nodeCanary());
    }

    KubernetesRunRuntime runtime() {
        return new KubernetesRunRuntime(client, shortConfig(), new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    static RunHandle handle(String runId) {
        return new RunHandle(runId, UnitNames.anchor(runId));
    }

    // ---- seeding: a whole unit, made with the arm's own builders ----

    void seedAnchor(String runId) {
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withNewMetadata().withName(UnitNames.anchor(runId)).withNamespace(NAMESPACE)
                .withLabels(UnitNames.labels(runId, UnitAnchor.ROLE))
                .withAnnotations(Map.of(UnitNames.RUN_ID_ANNOTATION, runId,
                        UnitAnchor.WALL_CLOCK_ANNOTATION, "600"))
                .endMetadata().build()).create();
    }

    void seedSecrets(String runId) {
        for (Secret secret : UnitSecrets.of(TestUnits.proxiedReview(runId), PodFixtures.CONFIG, owner(runId))) {
            client.secrets().inNamespace(NAMESPACE).resource(secret).create();
        }
    }

    void seedUnit(String runId) {
        RunUnitSpec spec = TestUnits.proxiedReview(runId);
        OwnerReference owner = owner(runId);
        seedAnchor(runId);
        seedSecrets(runId);
        client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .resource(UnitPolicies.unit(runId, PodFixtures.CONFIG, owner)).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .resource(UnitPolicies.proxy(runId, PodFixtures.CONFIG, owner)).create();
        client.pods().inNamespace(NAMESPACE).resource(ProxyPod.of(spec, PodFixtures.CONFIG, owner)).create();
        client.pods().inNamespace(NAMESPACE)
                .resource(UnitPod.of(new UnitContext(spec, PodFixtures.CONFIG, owner), PodFixtures.PROXY_IP)).create();
    }

    static OwnerReference owner(String runId) {
        return new OwnerReferenceBuilder().withApiVersion("v1").withKind("ConfigMap")
                .withName(UnitNames.anchor(runId)).withUid("TEST-uid").build();
    }

    /** Every object of the unit that can be listed (Secrets are counted by name). */
    List<HasMetadata> objectsOf(String runId) {
        String digest = UnitNames.digest(runId);
        List<HasMetadata> objects = new ArrayList<>();
        objects.addAll(client.configMaps().inNamespace(NAMESPACE).withLabel(UnitNames.UNIT_LABEL, digest).list()
                .getItems());
        objects.addAll(client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        objects.addAll(podsOf(runId));
        objects.addAll(secretsOf(runId));
        return objects;
    }

    List<HasMetadata> podsOf(String runId) {
        return new ArrayList<>(client.pods().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems());
    }

    List<Secret> secretsOf(String runId) {
        List<Secret> secrets = new ArrayList<>();
        for (String name : UnitNames.secretNames(runId)) {
            Secret secret = client.secrets().inNamespace(NAMESPACE).withName(name).get();
            if (secret != null) {
                secrets.add(secret);
            }
        }
        return secrets;
    }

    ConfigMap anchorOf(String runId) {
        return client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(runId)).get();
    }

    // ---- a stand-in kubelet ----

    void awaitPod(String name) {
        long deadline = System.nanoTime() + WAIT_FOR_POD.toNanos();
        while (client.pods().inNamespace(NAMESPACE).withName(name).get() == null) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the pod " + name + " was never created");
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted", e);
            }
        }
    }

    /** What a kubelet would write: the phase, a reason, and the init and main containers' states. */
    record Status(String phase, String reason, List<ContainerStatus> inits, List<ContainerStatus> containers) {
    }

    void setStatus(String name, Status status) {
        awaitPod(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod)
                .withNewStatus()
                .withPhase(status.phase())
                .withReason(status.reason())
                .withPodIP(PodFixtures.PROXY_IP)
                .withInitContainerStatuses(status.inits())
                .withContainerStatuses(status.containers())
                .endStatus()
                .build());
    }

    void markProxiesStarted(String runId) {
        setStatus(UnitNames.proxyPod(runId), new Status("Running", null, List.of(ended(ProxyPod.SEAL, 0)),
                List.of(started(ProxyPod.MODEL_PROXY), started(ProxyPod.EGRESS_PROXY), started(ProxyPod.FETCH_PROXY))));
    }

    /** The unit pod with its fetch done and its agent running. */
    void markAgentRunning(String runId) {
        setStatus(UnitNames.unitPod(runId), new Status("Running", null,
                List.of(ended(UnitPod.SEAL, 0), ended(UnitPod.FETCH, 0), ended(UnitPod.FETCH_CLOSED, 0),
                        started(UnitPod.PUBLISHER)),
                List.of(started(UnitPod.AGENT))));
    }

    /** How a unit pod ended: its phase and reason, and the publisher's and the agent's exit codes. */
    record Ended(String phase, String reason, int publisherExit, int agentExit) {
    }

    void markUnitEnded(String runId, Ended ended) {
        setStatus(UnitNames.unitPod(runId), new Status(ended.phase(), ended.reason(),
                List.of(ended(UnitPod.SEAL, 0), ended(UnitPod.FETCH, 0), ended(UnitPod.FETCH_CLOSED, 0),
                        ended(UnitPod.PUBLISHER, ended.publisherExit())),
                List.of(ended(UnitPod.AGENT, ended.agentExit()))));
    }

    static ContainerStatus started(String name) {
        return new ContainerStatusBuilder().withName(name).withStarted(true)
                .withNewState().withNewRunning().endRunning().endState().build();
    }

    static ContainerStatus waiting(String name, String reason) {
        return new ContainerStatusBuilder().withName(name)
                .withNewState().withNewWaiting().withReason(reason).endWaiting().endState().build();
    }

    static ContainerStatus ended(String name, int exit) {
        return ended(name, exit, null);
    }

    static ContainerStatus ended(String name, int exit, String reason) {
        return new ContainerStatusBuilder().withName(name)
                .withNewState().withNewTerminated().withExitCode(exit).withReason(reason).endTerminated().endState()
                .build();
    }

    void markAnchorCancelled(String runId) {
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(runId)).edit(anchor ->
                new ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitTeardown.CANCELLED_ANNOTATION, UnitTeardown.CANCELLED)
                        .endMetadata().build());
    }

    CompletableFuture<RunHandle> createInBackground(String runId) {
        KubernetesRunRuntime runtime = runtime();
        return CompletableFuture.supplyAsync(() -> runtime.create(TestUnits.proxiedReview(runId)));
    }

    static RuntimeException failureOf(CompletableFuture<RunHandle> creating) {
        ExecutionException failed = assertThrows(ExecutionException.class, () -> creating.get(30, TimeUnit.SECONDS));
        return assertInstanceOf(RuntimeException.class, failed.getCause());
    }
}
