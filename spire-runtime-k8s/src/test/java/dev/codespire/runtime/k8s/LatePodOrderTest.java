package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * What the arm asks the API server to make for the pod that follows an agent, in order. Without its policy the pod has no
 * way out, and the namespace's default-deny then ends the publication with nothing that names the cause.
 */
@EnableKubernetesMockClient(crud = true)
class LatePodOrderTest {
    private static final String RUN = "TEST-run-late-order";
    private static final String NAMESPACE = MockUnits.NAMESPACE;

    KubernetesClient client;
    KubernetesMockServer server;

    @Test
    void aPushGetsItsPolicyThenItsSecretThenItsPod() throws Exception {
        assertEquals(List.of("networkpolicies", "secrets", "pods"), madeFor(TestUnits.pushing(RUN), LatePublisher.PUSH));
    }

    @Test
    void aGateGetsItsPolicyThenItsSecretThenItsPod() throws Exception {
        assertEquals(List.of("networkpolicies", "secrets", "pods"), madeFor(TestUnits.held(RUN), LatePublisher.GATE));
    }

    /** The kinds of the objects that the step makes, in order. */
    private List<String> madeFor(RunUnitSpec spec, LatePublisher kind) throws Exception {
        MockUnits units = new MockUnits(client);
        PublishStep step = afterAnEndedAgent(units, spec);

        CompletableFuture<PublishEnd> publishing = CompletableFuture.supplyAsync(() -> step.publish(RUN, Map.of(), line -> { }));
        units.setStatus(kind.podName(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));
        publishing.get(30, TimeUnit.SECONDS);

        List<String> made = requests().stream().filter(request -> "POST".equals(request.getMethod()))
                .map(request -> request.getPath().replaceAll("\\?.*", "").replaceAll(".*/", "")).toList();
        // The first ones are this test's own: the anchor and the pod of the agent.
        assertEquals(List.of("configmaps", "pods"), made.subList(0, 2));
        assertNotNull(client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(kind.policyName(RUN)).get(),
                "the policy is not the one of this pod");
        return made.subList(2, made.size());
    }

    private PublishStep afterAnEndedAgent(MockUnits units, RunUnitSpec spec) {
        KubernetesRuntimeConfig config = MockUnits.shortConfig();
        DiskHandoff disk = new DiskHandoff(client, NAMESPACE, config.publish());
        UnitContext unit = new UnitContext(spec, config, MockUnits.owner(RUN));
        units.seedAnchor(RUN);
        client.pods().inNamespace(NAMESPACE).resource(UnitPod.of(unit, PodFixtures.PROXY_IP, disk)).create();
        units.setStatus(UnitNames.unitPod(RUN), new MockUnits.Status("Succeeded", null, List.of(), List.of()));
        PublishStep step = new PublishStep(client, config, disk);
        step.hold(unit);
        return step;
    }

    private List<RecordedRequest> requests() throws InterruptedException {
        List<RecordedRequest> requests = new ArrayList<>();
        int received = server.getRequestCount();
        for (int index = 0; index < received; index++) {
            requests.add(server.takeRequest(1, TimeUnit.SECONDS));
        }
        return requests;
    }
}
