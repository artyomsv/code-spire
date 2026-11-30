package dev.codespire.runtime.k8s;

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
        String runId = spec.runId();
        ConfigMap created;
        try {
            created = client.configMaps().inNamespace(namespace).resource(anchorOf(spec)).create();
        } catch (KubernetesClientException e) {
            if (e.getCode() == HttpURLConnection.HTTP_CONFLICT) {
                throw new RuntimeCallFailedException("the unit " + UnitNames.anchor(runId) + " of run " + runId
                        + " already exists in namespace " + namespace + "; a unit is never adopted");
            }
            throw e;
        }
        return ownerOf(created);
    }

    private ConfigMap anchorOf(RunUnitSpec spec) {
        String runId = spec.runId();
        Map<String, String> annotations = new LinkedHashMap<>();
        annotations.put(UnitNames.RUN_ID_ANNOTATION, runId);
        annotations.put(WALL_CLOCK_ANNOTATION, String.valueOf(spec.wallClock().toSeconds()));
        return new ConfigMapBuilder()
                .withNewMetadata()
                .withName(UnitNames.anchor(runId))
                .withNamespace(namespace)
                .withLabels(UnitNames.labels(runId, ROLE))
                .withAnnotations(annotations)
                .endMetadata()
                .build();
    }

    private static OwnerReference ownerOf(ConfigMap created) {
        return new OwnerReferenceBuilder()
                .withApiVersion("v1")
                .withKind("ConfigMap")
                .withName(created.getMetadata().getName())
                .withUid(created.getMetadata().getUid())
                .withController(true)
                .withBlockOwnerDeletion(true)
                .build();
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
