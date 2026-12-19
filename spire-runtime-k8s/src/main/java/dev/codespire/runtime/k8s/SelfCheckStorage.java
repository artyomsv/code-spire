package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The self-check's storage step: a run that writes code keeps its work on a claim, and a claim with no class is bound
 * only on a cluster that has a default one. The worker's Role is namespaced, so it cannot read the storage classes; it
 * makes one claim with no class, reads the class the API server gave it, and removes the claim.
 *
 * <p>A named class is not probed: a claim that waits for its first pod looks the same as a claim whose class does not
 * exist. A claim the API server refuses decides nothing either: a full quota of parked builds is not a cluster that
 * cannot run builds, and refusing the worker's start there would stop the publication those builds wait for.
 */
final class SelfCheckStorage {
    static final String CLASS_FIELD = "storageClass";
    private static final Logger LOG = LoggerFactory.getLogger(SelfCheckStorage.class);
    private static final String ONE_NODE_AT_A_TIME = "ReadWriteOnce";

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;

    SelfCheckStorage(KubernetesClient client, KubernetesRuntimeConfig config) {
        this.client = client;
        this.config = config;
    }

    static String claimName(String id) {
        return SelfCheckManifests.anchorName(id) + "-storage";
    }

    /** Returns when a claim of this deployment gets a class, or when that could not be asked. */
    void verify(String id) {
        if (!config.publish().storageClass().isEmpty()) {
            return;
        }
        PersistentVolumeClaim created;
        try {
            created = client.persistentVolumeClaims().inNamespace(config.namespace()).resource(probe(id)).create();
        } catch (KubernetesClientException refused) {
            warnUnasked(refused);
            return;
        }
        try {
            judge(created);
        } finally {
            remove(created);
        }
    }

    /** The class the API server wrote into a claim that named none; none means the cluster has no default class. */
    static void judge(PersistentVolumeClaim created) {
        String given = created.getSpec() == null ? null : created.getSpec().getStorageClassName();
        if (given == null || given.isBlank()) {
            throw new ClusterNotFitException(ClusterNotFitException.NO_STORAGE_CLASS,
                    "a claim that names no storage class got none, so the cluster has no default class and a build's "
                            + "disk would never bind; name one in SPIRE_RUN_K8S_DISK_STORAGE_CLASS");
        }
        try (MDC.MDCCloseable field = MDC.putCloseable(CLASS_FIELD, given)) {
            LOG.info("a build's disk gets the cluster's default storage class; name a class to choose another");
        }
    }

    PersistentVolumeClaim probe(String id) {
        return new PersistentVolumeClaimBuilder()
                .withNewMetadata()
                .withName(claimName(id))
                .withNamespace(config.namespace())
                .withLabels(SelfCheckManifests.labels(id))
                .endMetadata()
                .withNewSpec()
                .withAccessModes(ONE_NODE_AT_A_TIME)
                .withNewResources().addToRequests("storage", new Quantity(config.publish().diskSize())).endResources()
                .endSpec()
                .build();
    }

    private void remove(PersistentVolumeClaim created) {
        try {
            client.resource(created).delete();
        } catch (KubernetesClientException refused) {
            try (MDC.MDCCloseable answer = MDC.putCloseable(ClusterSelfCheck.ANSWER_FIELD,
                    ApiServerFault.describe(refused))) {
                LOG.warn("could not remove the self-check's claim; the next start removes it");
            }
        }
    }

    private static void warnUnasked(KubernetesClientException refused) {
        try (MDC.MDCCloseable answer = MDC.putCloseable(ClusterSelfCheck.ANSWER_FIELD,
                ApiServerFault.describe(refused))) {
            LOG.warn("the self-check could not make its claim, so the storage class of a build's disk is not checked");
        }
    }
}
