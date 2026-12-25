package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What a real API server fills in a policy must not make it look like a wrong one. With the chart's own Role. */
@Tag("kind")
class LatePolicyIT {
    private static final Duration WAIT = Duration.ofSeconds(20);

    private final String runId = ClusterUnits.runId();
    private String namespace;
    private KubernetesClient worker;

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-late-policy");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    private UnitContext unitWith(KubernetesRuntimeConfig config) {
        return new UnitContext(StoredUnits.permitted(runId), config, UnitAnchor.ownerOf(KindCluster.client().configMaps()
                .inNamespace(namespace).withName(UnitNames.anchor(runId)).get()));
    }

    private String uid() {
        return KindCluster.client().network().v1().networkPolicies().inNamespace(namespace)
                .withName(LatePublisher.PERMITTED.policyName(runId)).get().getMetadata().getUid();
    }

    @Test
    void aPolicyIsUsedAgainUntilTheRuleOfTheStoreChanges() {
        worker.configMaps().inNamespace(namespace).resource(new ConfigMapBuilder().withNewMetadata()
                .withName(UnitNames.anchor(runId)).withNamespace(namespace).endMetadata().build()).create();
        KubernetesRuntimeConfig config = ClusterUnits.config(namespace);
        LatePolicy policies = new LatePolicy(worker, namespace, WAIT);
        assertEquals(Optional.empty(), policies.renewed(unitWith(config)));
        String first = uid();

        assertEquals(Optional.empty(), policies.renewed(unitWith(config)));
        assertEquals(first, uid(), "an equal policy was made again");

        assertEquals(Optional.empty(), policies.renewed(unitWith(config.withStore(StorePeer.block("10.255.0.5/32", 9000)))));
        assertNotEquals(first, uid(), "a corrected rule did not reach the policy");
    }
}
