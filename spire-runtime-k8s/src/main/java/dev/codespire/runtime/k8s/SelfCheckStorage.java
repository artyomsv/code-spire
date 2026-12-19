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
 * <p>It warns and never refuses. A review, a specification and a plan need no disk, so a worker that runs only those
 * must start on a cluster with no storage at all, and a cluster may bind a claim with no class to a volume made by
 * hand. The warning is the one line that tells an operator, at startup and not at the first build, that /fix and
 * builds will find no disk; the class it names is how they see which of two default classes the cluster picked.
 *
 * <p>A named class is not probed: a claim that waits for its first pod looks the same as a claim whose class does not
 * exist. A claim the API server refuses, such as on a quota full of parked builds, says nothing about the class.
 */
final class SelfCheckStorage {
    static final String CLASS_FIELD = "storageClass";
    static final String CLASS_VARIABLE = "SPIRE_RUN_K8S_DISK_STORAGE_CLASS";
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

    /** Logs the class a claim of this deployment gets, or that it gets none; never throws for either. */
    void report(String id) {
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

    /** The class the API server wrote into a claim that named none, or empty: the cluster has no default class. */
    static String givenClass(PersistentVolumeClaim created) {
        String given = created.getSpec() == null ? null : created.getSpec().getStorageClassName();
        return given == null ? "" : given.strip();
    }

    private static void judge(PersistentVolumeClaim created) {
        String given = givenClass(created);
        if (given.isEmpty()) {
            LOG.warn("a claim that names no storage class got none: this cluster has no default class, so the disk "
                    + "of /fix and of a build will not bind unless a volume is made for it by hand; reviews, "
                    + "specifications and plans need no disk. Name a class in " + CLASS_VARIABLE);
            return;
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
