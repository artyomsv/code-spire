package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.NodeSelector;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirement;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodStatus;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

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

    private final KubernetesClient client;
    private final MockUnits units;
    private final RunUnitSpec spec;
    private final String runId;
    private final KubernetesRuntimeConfig config;

    /** @param initSeconds the create gives up this long, and 11 s more, after the first proxies started */
    MovingUnit(KubernetesClient client, RunUnitSpec spec, int initSeconds) {
        this.client = client;
        this.units = new MockUnits(client);
        this.spec = spec;
        this.runId = spec.runId();
        this.config = config(initSeconds);
    }

    /** With a start timeout of 10 s a pod is without a node for 2 s before the unit moves. */
    private static KubernetesRuntimeConfig config(int initSeconds) {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(), base.egressImage(),
                base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(), base.dnsLabels(),
                base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(), base.sealTimeout(),
                Duration.ofSeconds(1), Duration.ofSeconds(10), Duration.ofSeconds(initSeconds),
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

    /** The scheduler puts the new proxy pod on {@code node}, and its proxies start. */
    Pod placeProxy(String node, String ip) {
        return place(UnitNames.proxyPod(runId), node, ip,
                List.of(started(ProxyPod.MODEL_PROXY), started(ProxyPod.EGRESS_PROXY), started(ProxyPod.FETCH_PROXY)));
    }

    Pod placeWeb(String node, String ip) {
        return place(UnitNames.webPod(runId), node, ip, List.of(started(WebPod.WEB_PROXY)));
    }

    private Pod place(String name, String node, String ip, List<ContainerStatus> proxies) {
        Pod created = awaitNew(name);
        bind(name, node);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod).withNewStatus()
                .withPhase("Running").withPodIP(ip).withInitContainerStatuses(ended(PodSupport.SEAL, 0))
                .withContainerStatuses(proxies).endStatus().build());
        return created;
    }

    private void bind(String name, String node) {
        client.pods().inNamespace(NAMESPACE).withName(name)
                .edit(pod -> new PodBuilder(pod).editSpec().withNodeName(node).endSpec().build());
    }

    /** The scheduler finds no node for the new pod {@code name}. */
    Pod refuse(String name, String message) {
        Pod created = awaitNew(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod).withNewStatus()
                .withPhase("Pending").addNewCondition().withType("PodScheduled").withStatus("False")
                .withReason("Unschedulable").withMessage(message).endCondition().endStatus().build());
        return created;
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
        NodeSelector required = pod.getSpec().getAffinity().getNodeAffinity()
                .getRequiredDuringSchedulingIgnoredDuringExecution();
        List<String> nodes = new ArrayList<>();
        if (required == null) {
            return nodes;
        }
        for (NodeSelectorRequirement field : required.getNodeSelectorTerms().getFirst().getMatchFields()) {
            if (!"metadata.name".equals(field.getKey()) || !"NotIn".equals(field.getOperator())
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
