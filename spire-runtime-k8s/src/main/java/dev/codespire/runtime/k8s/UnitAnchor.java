package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * A unit's anchor: the ConfigMap that owns every other object of the unit and names its run id, so the unit can be
 * discovered after a restart. It is created first and deleted last.
 */
final class UnitAnchor {

    static final String ROLE = "anchor";

    static final String WALL_CLOCK_ANNOTATION = "dev.codespire/wall-clock-seconds";

    /** Not the worker's own {@code runId} key: closing it here would remove the caller's run id from the MDC. */
    static final String RUN_ID_FIELD = "anchorRunId";

    static final String ANCHOR_NAME_FIELD = "anchorName";

    static final String EXPECTED_ANCHOR_NAME_FIELD = "expectedAnchorName";

    private static final Logger LOG = LoggerFactory.getLogger(UnitAnchor.class);

    private final KubernetesClient client;

    private final String namespace;

    UnitAnchor(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * An existing anchor is an error: a redelivered command is stopped earlier, and nothing here is adopted. It is
     * named with no cause: fabric8's exception carries the API server's URL, the request and the raw Status.
     */
    OwnerReference create(RunUnitSpec spec) {
        return create(spec, null);
    }

    /** @param hold the binding of a held build, written with the anchor so no object of it exists without the hold; or null */
    OwnerReference create(RunUnitSpec spec, PublicationKey hold) {
        String runId = spec.runId();
        ConfigMap created;
        try {
            created = client.configMaps().inNamespace(namespace).resource(anchorOf(spec, hold)).create();
        } catch (KubernetesClientException e) {
            if (e.getCode() == HttpURLConnection.HTTP_CONFLICT) {
                throw new RuntimeCallFailedException("the unit " + UnitNames.anchor(runId) + " of run " + runId
                        + " already exists in namespace " + namespace + "; a unit is never adopted");
            }
            throw e;
        }
        return ownerOf(created);
    }

    private ConfigMap anchorOf(RunUnitSpec spec, PublicationKey hold) {
        String runId = spec.runId();
        Map<String, String> annotations = new LinkedHashMap<>();
        annotations.put(UnitNames.RUN_ID_ANNOTATION, runId);
        annotations.put(WALL_CLOCK_ANNOTATION, String.valueOf(spec.wallClock().toSeconds()));
        if (hold != null) {
            annotations.put(UnitNames.HOLD_KEY, hold.value());
        }
        return new ConfigMapBuilder()
                .withNewMetadata()
                .withName(UnitNames.anchor(runId))
                .withNamespace(namespace)
                .withLabels(UnitNames.labels(runId, ROLE))
                .withAnnotations(annotations)
                .endMetadata()
                .build();
    }

    static OwnerReference ownerOf(ConfigMap created) {
        return new OwnerReferenceBuilder()
                .withApiVersion("v1")
                .withKind("ConfigMap")
                .withName(created.getMetadata().getName())
                .withUid(created.getMetadata().getUid())
                .withController(true)
                .withBlockOwnerDeletion(true)
                .build();
    }

    /** The run's anchor, or empty when the unit is gone. A read the API server refused is named by its code and reason. */
    Optional<ConfigMap> read(String runId) {
        try {
            return Optional.ofNullable(client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId)).get());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not read the anchor of run " + runId, refused);
        }
    }

    /** Presence, not validity: a damaged hold must keep the work, never authorise its deletion. */
    static boolean isHeld(ConfigMap anchor) {
        return annotation(anchor, UnitNames.HOLD_KEY).isPresent();
    }

    static Optional<String> holdOf(ConfigMap anchor) {
        return annotation(anchor, UnitNames.HOLD_KEY);
    }

    static Optional<String> permitOf(ConfigMap anchor) {
        return annotation(anchor, UnitNames.PERMIT_ANNOTATION);
    }

    private static Optional<String> annotation(ConfigMap anchor, String key) {
        Map<String, String> annotations = anchor.getMetadata().getAnnotations();
        return Optional.ofNullable(annotations == null ? null : annotations.get(key));
    }

    /** Written before the permit's publisher pod is made, so a pod that is gone later is known to have been. */
    void markPermit(String runId, UUID permitId) {
        markPermit(runId, permitId, ExpectedMark.unmarked());
    }

    record ExpectedMark(String id) {
        static ExpectedMark unmarked() { return new ExpectedMark(null); }
        static ExpectedMark spent(String id) { return new ExpectedMark(UUID.fromString(id).toString()); }
    }

    void markPermit(String runId, UUID permitId, ExpectedMark previous) {
        client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId)).edit(current -> {
            if (!permitOf(current).equals(Optional.ofNullable(previous.id()))) throw new IllegalStateException(HeldPublication.ANOTHER_PERMIT);
            return new ConfigMapBuilder(current).editMetadata()
                    .addToAnnotations(UnitNames.PERMIT_ANNOTATION, permitId.toString()).endMetadata().build();
        });
    }

    /** Only after a publisher pod that never started was deleted: the permit may then be tried again. */
    void clearPermit(String runId) {
        client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId)).edit(current ->
                new ConfigMapBuilder(current).editMetadata()
                        .removeFromAnnotations(UnitNames.PERMIT_ANNOTATION).endMetadata().build());
    }

    /** Every anchor in the namespace whose name is the one its run id annotation names. */
    List<RunHandle> discover() {
        List<ConfigMap> anchors;
        try {
            anchors = client.configMaps().inNamespace(namespace).withLabel(UnitNames.ROLE_LABEL, ROLE).list()
                    .getItems();
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not list the units in namespace " + namespace, refused);
        }
        List<RunHandle> units = new ArrayList<>();
        for (ConfigMap anchor : anchors) {
            unitOf(anchor).ifPresent(units::add);
        }
        return List.copyOf(units);
    }

    /**
     * The unit an anchor stands for, or empty when it names no run id, or when its name is not the one this arm
     * gives that run id: acting on such an anchor could destroy another unit's objects.
     */
    static Optional<RunHandle> unitOf(ConfigMap anchor) {
        Map<String, String> annotations = anchor.getMetadata().getAnnotations();
        String runId = annotations == null ? null : annotations.get(UnitNames.RUN_ID_ANNOTATION);
        if (runId == null) {
            return Optional.empty();
        }
        String name = anchor.getMetadata().getName();
        if (!UnitNames.anchor(runId).equals(name)) {
            warnForeign(name, runId);
            return Optional.empty();
        }
        return Optional.of(new RunHandle(runId, name));
    }

    private static void warnForeign(String name, String runId) {
        try (MDC.MDCCloseable anchorName = MDC.putCloseable(ANCHOR_NAME_FIELD, name);
                MDC.MDCCloseable run = MDC.putCloseable(RUN_ID_FIELD, runId);
                MDC.MDCCloseable expected = MDC.putCloseable(EXPECTED_ANCHOR_NAME_FIELD, UnitNames.anchor(runId))) {
            LOG.warn("skipping an anchor whose name is not the one its run id names");
        }
    }
}
