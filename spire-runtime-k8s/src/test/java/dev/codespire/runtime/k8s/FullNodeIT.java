package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Node;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A full node on a real cluster with two nodes that take pods (artyomsv/code-spire#763). The proxy pod prefers the node
 * that is not the control plane, so that one is filled until it has room for a proxy pod and none for a unit pod. This is
 * the one test that needs a second node, so it has a tag, a task and a CI job of its own.
 */
@Tag("two-nodes")
class FullNodeIT {

    /** In millicores. More than a proxy pod asks for (100) and less than a unit pod does (250). */
    private static final int ROOM_LEFT = 170;

    private static final String CPU = "cpu";

    private static final Duration ABOUT_TWO_MINUTES = Duration.ofSeconds(150);

    private String namespace;

    @AfterEach
    void removeTheNamespace() {
        ClusterUnits.deleteNamespace(namespace);
    }

    @Test
    void aUnitWhoseFirstNodeIsFullStartsOnTheOtherNode() {
        namespace = KindCluster.newNamespace("test-full-node");
        KubernetesRunRuntime runtime = ClusterUnits.runtime(ClusterUnits.config(namespace));
        String full = theNodeThatIsNotTheControlPlane();
        fill(full);
        String runId = ClusterUnits.runId();
        long began = System.nanoTime();

        RunHandle handle = runtime.create(ClusterUnits.unit(runId, "echo TEST-agent-line"));

        Duration took = Duration.ofNanos(System.nanoTime() - began);
        Pod proxy = ClusterUnits.pod(namespace, UnitNames.proxyPod(runId));
        Pod unit = ClusterUnits.pod(namespace, UnitNames.unitPod(runId));
        assertEquals(List.of(full), MovingUnit.avoided(proxy), "the unit did not start on the full node first");
        assertEquals(proxy.getSpec().getNodeName(), unit.getSpec().getNodeName(), "the model calls would leave the node");
        assertEquals(0, UnitStart.exitOf(proxy, PodSupport.SEAL), "the second proxy pod's seal");
        assertEquals(0, UnitStart.exitOf(unit, PodSupport.SEAL), "the second unit pod's seal");
        assertTrue(ClusterUnits.attach(runtime, handle, LogChannel.AGENT).contains("TEST-agent-line"));
        assertTrue(took.compareTo(ABOUT_TWO_MINUTES) < 0, "it took " + took);
    }

    private static String theNodeThatIsNotTheControlPlane() {
        List<String> workers = KindCluster.client().nodes().list().getItems().stream()
                .filter(node -> !node.getMetadata().getLabels().containsKey(NodePlacement.CONTROL_PLANE_LABEL))
                .map(node -> node.getMetadata().getName()).toList();
        assertEquals(1, workers.size(), "this test needs a control plane and one more node");
        return workers.getFirst();
    }

    /** One pod that asks for all the CPU of the node that is free, but {@link #ROOM_LEFT}. It uses none. */
    private void fill(String nodeName) {
        Node node = KindCluster.client().nodes().withName(nodeName).get();
        int free = millicores(node.getStatus().getAllocatable().get(CPU)) - requestedOn(nodeName) - ROOM_LEFT;
        assertTrue(free > 0, "the node has no CPU to take");
        Pod filler = new PodBuilder()
                .withNewMetadata().withName("test-filler").withNamespace(namespace).addToLabels("spire-test", "TEST")
                .endMetadata()
                .withNewSpec()
                .withNodeName(nodeName)
                .withRestartPolicy("Never")
                .withTerminationGracePeriodSeconds(1L)
                .addNewContainer()
                .withName("filler").withImage(KindCluster.UNIT_IMAGE).withImagePullPolicy("IfNotPresent")
                .withCommand("sleep", "3600")
                .withSecurityContext(KindCluster.restricted())
                .withNewResources().withRequests(Map.of(CPU, new Quantity(free + "m"))).endResources()
                .endContainer()
                .endSpec()
                .build();
        KindCluster.client().pods().inNamespace(namespace).resource(filler).create();
        KindCluster.client().pods().inNamespace(namespace).withName("test-filler").waitUntilCondition(
                pod -> pod != null && pod.getStatus() != null && "Running".equals(pod.getStatus().getPhase()),
                60, TimeUnit.SECONDS);
    }

    private static int requestedOn(String nodeName) {
        int sum = 0;
        for (Pod pod : KindCluster.client().pods().inAnyNamespace().list().getItems()) {
            if (!nodeName.equals(pod.getSpec().getNodeName()) || UnitStart.hasEnded(pod)) {
                continue;
            }
            for (Container container : pod.getSpec().getContainers()) {
                Map<String, Quantity> requests = container.getResources() == null ? null
                        : container.getResources().getRequests();
                sum += requests == null ? 0 : millicores(requests.get(CPU));
            }
        }
        return sum;
    }

    private static int millicores(Quantity cpu) {
        return cpu == null ? 0 : cpu.getNumericalAmount().multiply(BigDecimal.valueOf(1_000)).intValue();
    }
}
