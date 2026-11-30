package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The self-check's removals on the mock API server (CRUD mode). No kubelet runs there, so a probe pod never starts and
 * the check fails on its own deadline: the short config gives it three seconds.
 */
@EnableKubernetesMockClient(crud = true)
class SelfCheckCleanupTest {

    private static final String NAMESPACE = MockUnits.NAMESPACE;

    private static final String OLD = "1970-01-01T00:00:00Z";

    KubernetesMockServer server;

    KubernetesClient client;

    private ClusterSelfCheck check() {
        return new ClusterSelfCheck(client, MockUnits.shortConfig(), Clock.systemUTC());
    }

    private static ObjectMeta meta(String name, Map<String, String> labels, String created) {
        return new ObjectMetaBuilder().withName(name).withNamespace(NAMESPACE).withLabels(labels)
                .withCreationTimestamp(created).build();
    }

    /** A pod, a policy and an anchor of one check, created at {@code created}. */
    private void seedCheck(String id, String created) {
        Map<String, String> labels = SelfCheckManifests.labels(id);
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withMetadata(meta(SelfCheckManifests.anchorName(id), labels, created)).build()).create();
        client.pods().inNamespace(NAMESPACE).resource(new PodBuilder()
                .withMetadata(meta(SelfCheckManifests.podName(id, "peer"), labels, created)).build()).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(new NetworkPolicyBuilder()
                .withMetadata(meta(SelfCheckManifests.podName(id, "peer"), labels, created)).build()).create();
    }

    /** The names of every object of the namespace that carries the self-check's role. */
    private List<String> selfCheckObjects() {
        Map<String, String> role = Map.of(UnitNames.ROLE_LABEL, SelfCheckManifests.ROLE);
        List<HasMetadata> objects = new ArrayList<>();
        objects.addAll(client.pods().inNamespace(NAMESPACE).withLabels(role).list().getItems());
        objects.addAll(client.network().v1().networkPolicies().inNamespace(NAMESPACE).withLabels(role).list()
                .getItems());
        objects.addAll(client.configMaps().inNamespace(NAMESPACE).withLabels(role).list().getItems());
        return objects.stream().map(object -> object.getKind() + "/" + object.getMetadata().getName()).sorted()
                .toList();
    }

    @Test
    void leftoversOlderThanTenMinutesAreRemovedAndYoungerOnesAreKept() {
        seedCheck("0000aaaa", OLD);
        seedCheck("0000bbbb", Instant.now().toString());
        String unitAnchor = UnitNames.anchor("TEST-run-not-a-check");
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withMetadata(meta(unitAnchor, UnitNames.labels("TEST-run-not-a-check", "anchor"), OLD)).build())
                .create();

        check().removeLeftovers();

        String young = SelfCheckManifests.anchorName("0000bbbb");
        assertEquals(List.of("ConfigMap/" + young, "NetworkPolicy/" + young + "-peer", "Pod/" + young + "-peer"),
                selfCheckObjects());
        assertEquals(unitAnchor, client.configMaps().inNamespace(NAMESPACE).withName(unitAnchor).get()
                .getMetadata().getName(), "a unit's anchor is never a self-check leftover");
    }

    @Test
    void theChecksOwnObjectsAreRemovedWhenAProbeFails() {
        seedCheck("0000bbbb", Instant.now().toString());

        ClusterNotFitException failed = assertThrows(ClusterNotFitException.class,
                () -> check().probeOnce(SelfCheckManifestsTest.WORKER));

        assertEquals(ClusterNotFitException.SELF_CHECK_UNFINISHED, failed.reason());
        String young = SelfCheckManifests.anchorName("0000bbbb");
        assertEquals(List.of("ConfigMap/" + young, "NetworkPolicy/" + young + "-peer", "Pod/" + young + "-peer"),
                selfCheckObjects(), "only this check's objects are removed; another worker's check is kept");
    }

    @Test
    void aMissingNamespaceIsNamed() {
        server.expect().post().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods").andReturn(404,
                new StatusBuilder().withCode(404).withReason("NotFound").withMessage("TEST not found").build())
                .always();

        ClusterNotFitException failed = assertThrows(ClusterNotFitException.class,
                () -> check().probeOnce(SelfCheckManifestsTest.WORKER));

        assertEquals(ClusterNotFitException.RUN_NAMESPACE_MISSING, failed.reason());
        assertEquals(List.of(), selfCheckObjects(), "the anchor and the policies made before the refusal are removed");
    }
}
