package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublicationKey;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A held unit on the fabric8 mock API server, seeded with the arm's own builders. */
final class HeldMocks {
    static final String NAMESPACE = MockUnits.NAMESPACE;
    static final PublicationKey BINDING = new PublicationKey("c".repeat(64));

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config = MockUnits.shortConfig();

    HeldMocks(KubernetesClient client) {
        this.client = client;
    }

    DiskHandoff disk() {
        return new DiskHandoff(client, NAMESPACE, config.publish());
    }

    UnitContext unit(String runId) {
        return new UnitContext(TestUnits.held(runId), config, MockUnits.owner(runId));
    }

    /** The anchor of a held build, with any further annotation a test needs on it. */
    void seedAnchor(String runId, Map<String, String> more) {
        Map<String, String> annotations = new LinkedHashMap<>();
        annotations.put(UnitNames.RUN_ID_ANNOTATION, runId);
        annotations.put(KubernetesRunRuntime.WALL_CLOCK_ANNOTATION, "600");
        annotations.put(UnitNames.HOLD_KEY, BINDING.value());
        annotations.putAll(more);
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withNewMetadata().withName(UnitNames.anchor(runId)).withNamespace(NAMESPACE)
                .withLabels(UnitNames.labels(runId, KubernetesRunRuntime.ANCHOR_ROLE))
                .withAnnotations(annotations).endMetadata().build()).create();
    }

    /** What park leaves: the anchor and the claim. */
    void seedParked(String runId) {
        seedAnchor(runId, Map.of());
        disk().createHeld(runId, MockUnits.owner(runId));
    }

    /** A build whose agent and gate have ended and that nobody parked: every pod, Secret and policy is still there. */
    void seedBuilt(String runId) {
        UnitContext unit = unit(runId);
        OwnerReference owner = unit.anchor();
        seedParked(runId);
        for (Secret secret : UnitSecrets.of(unit.spec(), config, owner)) {
            client.secrets().inNamespace(NAMESPACE).resource(secret).create();
        }
        client.secrets().inNamespace(NAMESPACE).resource(UnitSecrets.publisher(unit)).create();
        for (NetworkPolicy policy : List.of(UnitPolicies.unit(runId, config, owner),
                UnitPolicies.proxy(runId, config, owner), UnitPolicies.late(unit, runId, LatePublisher.GATE))) {
            client.network().v1().networkPolicies().inNamespace(NAMESPACE).resource(policy).create();
        }
        client.pods().inNamespace(NAMESPACE).resource(ProxyPod.of(unit.spec(), config, owner)).create();
        client.pods().inNamespace(NAMESPACE).resource(UnitPod.of(unit, PodFixtures.PROXY_IP, disk())).create();
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(unit, disk(), LatePublisher.GATE)).create();
    }

    /** Every object of the unit that is left, by kind and name; Secrets are looked up by name, the arm's own way. */
    List<String> left(String runId) {
        String digest = UnitNames.digest(runId);
        List<HasMetadata> objects = new ArrayList<>();
        objects.addAll(client.configMaps().inNamespace(NAMESPACE).withLabel(UnitNames.UNIT_LABEL, digest).list()
                .getItems());
        objects.addAll(client.persistentVolumeClaims().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        objects.addAll(client.pods().inNamespace(NAMESPACE).withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        objects.addAll(client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        for (String name : UnitNames.everySecretName(runId)) {
            Secret secret = client.secrets().inNamespace(NAMESPACE).withName(name).get();
            if (secret != null) {
                objects.add(secret);
            }
        }
        return objects.stream().map(object -> object.getKind() + "/" + object.getMetadata().getName()).sorted().toList();
    }

    static List<String> anchorAndClaim(String runId) {
        return List.of("ConfigMap/" + UnitNames.anchor(runId), "PersistentVolumeClaim/" + UnitNames.handoffClaim(runId));
    }
}
