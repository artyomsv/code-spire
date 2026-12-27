package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;
import static dev.codespire.runtime.k8s.MockUnits.waiting;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.NodeSelector;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirement;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodStatus;
import io.fabric8.kubernetes.api.model.PodStatusBuilder;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

/**
 * One unit whose create runs in the background, with the scheduler and the kubelet that the mock API server does not have.
 * A pod keeps its name when the unit moves, so each step here waits for a pod that nobody has placed or refused yet.
 */
final class MovingUnit {

    /** What the scheduler says about a unit pod whose proxy pod's node is full. */
    static final String FULL =
            "0/3 nodes are available: 1 Insufficient memory, 2 node(s) didn't match pod affinity rules.";

    static final String NODE_A = "test-node-a";
    static final String NODE_B = "test-node-b";

    private static final Duration WAIT_FOR_POD = Duration.ofSeconds(20);

    /** A unit then moves after 2 s without a node. */
    private static final int START_SECONDS = 10;

    private final KubernetesClient client;
    private final MockUnits units;
    private final RunUnitSpec spec;
    private final String runId;
    private final KubernetesRuntimeConfig config;

    /** @param initSeconds the create gives up this long, and 11 s more, after the first proxies started */
    MovingUnit(KubernetesClient client, RunUnitSpec spec, int initSeconds) {
        this(client, spec, config(START_SECONDS, initSeconds));
    }

    MovingUnit(KubernetesClient client, RunUnitSpec spec, KubernetesRuntimeConfig config) {
        this.client = client;
        this.units = new MockUnits(client);
        this.spec = spec;
        this.runId = spec.runId();
        this.config = config;
    }

    /** A pod is without a node for a fifth of the start timeout before the unit moves. */
    static KubernetesRuntimeConfig config(int startSeconds, int initSeconds) {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(), base.egressImage(),
                base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(), base.dnsLabels(),
                base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(), base.sealTimeout(),
                Duration.ofSeconds(1), Duration.ofSeconds(startSeconds), Duration.ofSeconds(initSeconds),
                base.agentRequestCpu(), base.agentRequestMemory(), base.nodeCanary());
    }

    KubernetesRuntimeConfig config() {
        return config;
    }

    KubernetesRunRuntime runtime() {
        return new KubernetesRunRuntime(client, config, new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    CompletableFuture<RunHandle> create() {
        KubernetesRunRuntime runtime = runtime();
        return CompletableFuture.supplyAsync(() -> runtime.create(spec));
    }

    /** A new pod of this name, as it was created. */
    Pod awaitNew(String name) {
        long deadline = System.nanoTime() + WAIT_FOR_POD.toNanos();
        while (true) {
            Pod pod = client.pods().inNamespace(NAMESPACE).withName(name).get();
            if (pod != null && isUntouched(pod)) {
                return pod;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("no new pod " + name + " was created");
            }
            pause(100);
        }
    }

    private static boolean isUntouched(Pod pod) {
        PodStatus status = pod.getStatus();
        return pod.getSpec().getNodeName() == null
                && (status == null || (status.getPodIP() == null && status.getConditions().isEmpty()));
    }

    /** Runs only what makes and moves the pods. Nothing removes them after a failure, so a test can look at them. */
    CompletableFuture<RunHandle> startPods(HandoffStore handoff) {
        units.seedAnchor(runId);
        PairStart pair = new PairStart(client, config, handoff);
        return CompletableFuture.supplyAsync(() -> startedBy(pair));
    }

    private RunHandle startedBy(PairStart pair) {
        pair.start(new UnitContext(spec, config, MockUnits.owner(runId)));
        return MockUnits.handle(runId);
    }

    /** The API server refuses each delete of this pod, as when the scheduler was faster. The latch opens at the first. */
    static CountDownLatch refuseDeletes(KubernetesMockServer server, String pod) {
        CountDownLatch asked = new CountDownLatch(1);
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + pod)
                .andReply(HttpURLConnection.HTTP_CONFLICT, request -> conflictAfter(asked)).always();
        return asked;
    }

    private static Status conflictAfter(CountDownLatch asked) {
        asked.countDown();
        return new StatusBuilder().withCode(HttpURLConnection.HTTP_CONFLICT).withReason("Conflict").build();
    }

    /** The unit is cancelled between the next look at the mark and the one after it. */
    void cancelAfterOneLook(KubernetesMockServer server) {
        String path = "/api/v1/namespaces/" + NAMESPACE + "/configmaps/" + UnitNames.anchor(runId);
        ConfigMap unmarked = units.anchorOf(runId);
        ConfigMap marked = cancelledAnchor();
        server.expect().get().withPath(path).andReturn(HttpURLConnection.HTTP_OK, unmarked).once();
        server.expect().get().withPath(path).andReturn(HttpURLConnection.HTTP_OK, marked).always();
    }

    ConfigMap cancelledAnchor() {
        return new ConfigMapBuilder(units.anchorOf(runId)).editMetadata()
                .addToAnnotations(UnitTeardown.CANCELLED_ANNOTATION, UnitTeardown.CANCELLED).endMetadata().build();
    }

    /** The scheduler puts the new proxy pod on {@code node}, and its proxies start. */
    Pod placeProxy(String node, String ip) {
        return place(UnitNames.proxyPod(runId), new Place(node, ip), startedProxies());
    }

    /** The new proxy pod gets its node, and its proxies do not start yet. */
    void placeSlowProxy(String node) {
        String name = UnitNames.proxyPod(runId);
        awaitNew(name);
        bind(name, node);
    }

    void startSlowProxy(String ip) {
        listen(UnitNames.proxyPod(runId), ip, startedProxies());
    }

    /** The new proxy pod gets its node, and the registry does not give the image of one proxy. */
    void placeProxyWithoutAnImage(String node, String ip) {
        placeSlowProxy(node);
        listen(UnitNames.proxyPod(runId), ip, List.of(waiting(ProxyPod.MODEL_PROXY, "ImagePullBackOff"),
                started(ProxyPod.EGRESS_PROXY), started(ProxyPod.FETCH_PROXY)));
    }

    private static List<ContainerStatus> startedProxies() {
        return List.of(started(ProxyPod.MODEL_PROXY), started(ProxyPod.EGRESS_PROXY), started(ProxyPod.FETCH_PROXY));
    }

    Pod placeWeb(String node, String ip) {
        return place(UnitNames.webPod(runId), new Place(node, ip), List.of(started(WebPod.WEB_PROXY)));
    }

    /** Where the scheduler puts a pod, and the address the kubelet gives it. */
    private record Place(String node, String ip) {
    }

    private Pod place(String name, Place place, List<ContainerStatus> proxies) {
        Pod created = awaitNew(name);
        bind(name, place.node());
        listen(name, place.ip(), proxies);
        return created;
    }

    private void listen(String name, String ip, List<ContainerStatus> proxies) {
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod).withNewStatus()
                .withPhase("Running").withPodIP(ip).withInitContainerStatuses(ended(PodSupport.SEAL, 0))
                .withContainerStatuses(proxies).endStatus().build());
    }

    /** The scheduler chooses the node of the unit's own disk, and has not written the unit pod's. */
    void chooseTheNodeOfTheDisk(String node) {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(runId))
                .edit(claim -> new PersistentVolumeClaimBuilder(claim).editMetadata()
                        .addToAnnotations("volume.kubernetes.io/selected-node", node).endMetadata().build());
    }

    /** The disk could not be made on that node, and the storage takes the choice back. */
    void takeBackTheNodeOfTheDisk() {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(runId))
                .edit(claim -> new PersistentVolumeClaimBuilder(claim).editMetadata()
                        .removeFromAnnotations("volume.kubernetes.io/selected-node").endMetadata().build());
    }

    void bind(String name, String node) {
        client.pods().inNamespace(NAMESPACE).withName(name)
                .edit(pod -> new PodBuilder(pod).editSpec().withNodeName(node).endSpec().build());
    }

    /** The scheduler finds no node for the new pod {@code name}. */
    Pod refuse(String name, String message) {
        Pod created = awaitNew(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod)
                .withStatus(refusal("Unschedulable", message)).build());
        return created;
    }

    /** The status of a pod that the scheduler did not place. */
    static PodStatus refusal(String reason, String message) {
        return new PodStatusBuilder().withPhase("Pending").addNewCondition().withType("PodScheduled").withStatus("False")
                .withReason(reason).withMessage(message).endCondition().build();
    }

    Pod refuseUnitPod() {
        return refuse(UnitNames.unitPod(runId), FULL);
    }

    /** The unit pod gets its node after all, and its agent runs. */
    void runAgent(String node) {
        bind(UnitNames.unitPod(runId), node);
        units.markAgentRunning(runId);
    }

    Pod unitPod() {
        return client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).get();
    }

    Pod proxyPod() {
        return client.pods().inNamespace(NAMESPACE).withName(UnitNames.proxyPod(runId)).get();
    }

    /** The nodes that a pod may not go to, by the nodes' own names. */
    static List<String> avoided(Pod pod) {
        return required(pod, "NotIn");
    }

    /** The one node that a pod may go to. */
    static String onlyNode(Pod pod) {
        List<String> nodes = required(pod, "In");
        if (nodes.size() != 1) {
            throw new AssertionError("not bound to one node: " + nodes);
        }
        return nodes.getFirst();
    }

    private static List<String> required(Pod pod, String operator) {
        NodeSelector required = pod.getSpec().getAffinity().getNodeAffinity()
                .getRequiredDuringSchedulingIgnoredDuringExecution();
        List<String> nodes = new ArrayList<>();
        if (required == null) {
            return nodes;
        }
        for (NodeSelectorRequirement field : required.getNodeSelectorTerms().getFirst().getMatchFields()) {
            if (!"metadata.name".equals(field.getKey()) || !operator.equals(field.getOperator())
                    || field.getValues().size() != 1) {
                throw new AssertionError("the API server refuses this requirement, or it names no node: " + field);
            }
            nodes.addAll(field.getValues());
        }
        return nodes;
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }
}
