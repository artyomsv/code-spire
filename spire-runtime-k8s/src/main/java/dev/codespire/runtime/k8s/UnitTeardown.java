package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.DeletionPropagation;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Stops and removes a unit's objects. Every delete is by name or by the unit's own label, never by role alone, so a
 * teardown cannot reach another unit. A delete of an object that is already gone is success. Secrets are deleted by
 * name only: the arm may not list them.
 */
final class UnitTeardown {

    private static final Duration DROP_FETCH_SECRET = Duration.ofSeconds(10);

    static final String CANCELLED_ANNOTATION = "dev.codespire/cancelled";

    static final String CANCELLED = "true";

    /** How long {@code destroy} waits for the unit's last object to leave the listings. */
    static final Duration DESTROY_WAIT = Duration.ofSeconds(120);

    private static final Duration POLL = Duration.ofMillis(500);

    private final KubernetesClient client;

    private final String namespace;

    UnitTeardown(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * After a failed create: the pods, the proxy pod first since it holds the model credential, then every Secret by
     * name, so no credential outlives a unit that never started. When all of those deletes were accepted the rest of
     * the unit goes too. When one was refused the anchor and the policies stay, so the unit is still discoverable
     * and the watchdog tries again. Each fault is kept on {@code failure}, by its code and reason only.
     */
    void removeAfterFailedCreate(String runId, RuntimeException failure) {
        List<String> faults = new ArrayList<>();
        deleteEvery(runId, faults::add);
        if (faults.isEmpty()) {
            try {
                destroy(runId);
            } catch (KubernetesClientException refused) {
                faults.add("the rest of the unit: " + ApiServerFault.describe(refused));
            } catch (IllegalStateException late) {
                faults.add("the rest of the unit: " + late.getMessage());
            }
        }
        for (String fault : faults) {
            failure.addSuppressed(new RuntimeCallFailedException("could not delete " + fault));
        }
    }

    /**
     * Marks the anchor, runs {@code afterMark}, then deletes both pods and every Secret. Each step is attempted
     * whatever failed before it: one failed read of the anchor must not leave a paid agent running, or a credential
     * in its Secret. One exception at the end names every step that failed, by its code and reason only.
     */
    void cancel(String runId, Runnable afterMark) {
        List<String> faults = new ArrayList<>();
        try {
            markCancelled(runId);
        } catch (KubernetesClientException unmarked) {
            faults.add("the anchor " + UnitNames.anchor(runId) + ": " + ApiServerFault.describe(unmarked));
        }
        afterMark.run();
        deleteEvery(runId, faults::add);
        if (!faults.isEmpty()) {
            throw new RuntimeCallFailedException("cancel of run " + runId + ": " + faults.size()
                    + " step(s) failed: " + String.join("; ", faults));
        }
    }

    /** Each failed delete reaches {@code fault} as {@code <kind> <name>: <code and reason>}; none stops the rest. */
    private void deleteEvery(String runId, Consumer<String> fault) {
        for (String pod : List.of(UnitNames.proxyPod(runId), UnitNames.webPod(runId), UnitNames.unitPod(runId),
                UnitNames.publisherPod(runId))) {
            try {
                deletePod(pod);
            } catch (KubernetesClientException unstopped) {
                fault.accept("the pod " + pod + ": " + ApiServerFault.describe(unstopped));
            }
        }
        for (String secret : UnitNames.everySecretName(runId)) {
            try {
                deleteSecret(secret);
            } catch (KubernetesClientException kept) {
                fault.accept("the Secret " + secret + ": " + ApiServerFault.describe(kept));
            }
        }
    }

    void deleteSecrets(String runId) {
        for (String secret : UnitNames.everySecretName(runId)) {
            deleteSecret(secret);
        }
    }

    /**
     * The fetch has ended, so its forge credential is no longer needed. For a unit that cannot push it is a reader's, and
     * a refused delete leaves it until destroy. For a unit that pushes it is the same token as the write credential
     * (one machine account), so the delete is tried again for a while, and the unit does not run if it stays.
     */
    void dropFetchSecret(RunUnitSpec spec) {
        boolean pushes = UnitRefusals.pushes(spec);
        long deadline = System.nanoTime() + (pushes ? DROP_FETCH_SECRET.toNanos() : 0);
        try {
            TransientReads.within(() -> {
                deleteSecret(UnitNames.environmentSecret(spec.runId(), "fetch"));
                return null;
            }, deadline, "could not delete the clone's credential of run " + spec.runId());
        } catch (RuntimeCallFailedException kept) {
            if (pushes) {
                throw UnitNotStartedException.runtime(kept.getMessage());
            }
        }
    }

    void deleteSecret(String name) {
        client.secrets().inNamespace(namespace).withName(name).delete();
    }

    /** Marks the anchor before anything is stopped, so a {@code create} still running sees it. Once is enough. */
    void markCancelled(String runId) {
        String name = UnitNames.anchor(runId);
        ConfigMap anchor = client.configMaps().inNamespace(namespace).withName(name).get();
        if (anchor == null || isMarked(anchor)) {
            return;
        }
        try {
            client.configMaps().inNamespace(namespace).withName(name).edit(current -> new ConfigMapBuilder(current)
                    .editMetadata().addToAnnotations(CANCELLED_ANNOTATION, CANCELLED).endMetadata().build());
        } catch (KubernetesClientException e) {
            if (e.getCode() != HttpURLConnection.HTTP_NOT_FOUND) {
                throw e;
            }
        }
    }

    /** True when the anchor is marked cancelled, or is gone: a destroyed unit must not grow a pod either. */
    boolean isCancelled(String runId) {
        ConfigMap anchor = client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId)).get();
        return anchor == null || isMarked(anchor);
    }

    /**
     * Secrets by name, the anchor with foreground propagation, then whatever still carries the unit's label, until
     * nothing is listed.
     */
    void destroy(String runId) {
        deleteSecrets(runId);
        client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId))
                .withPropagationPolicy(DeletionPropagation.FOREGROUND).delete();
        String digest = UnitNames.digest(runId);
        long deadline = System.nanoTime() + DESTROY_WAIT.toNanos();
        while (true) {
            List<HasMetadata> left = listed(digest);
            if (left.isEmpty()) {
                return;
            }
            deleteEach(left);
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("destroy of run " + runId + ": " + names(left) + " still listed in "
                        + namespace + " after " + DESTROY_WAIT + "; look for a finalizer that holds them");
            }
            pause(runId);
        }
    }

    private List<HasMetadata> listed(String digest) {
        List<HasMetadata> left = new ArrayList<>();
        left.addAll(client.pods().inNamespace(namespace).withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        left.addAll(client.network().v1().networkPolicies().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        left.addAll(client.persistentVolumeClaims().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        left.addAll(client.configMaps().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        return left;
    }

    /** An object already being deleted is left to finish. */
    private void deleteEach(List<HasMetadata> left) {
        for (HasMetadata object : left) {
            if (object.getMetadata().getDeletionTimestamp() != null) {
                continue;
            }
            String name = object.getMetadata().getName();
            if (object instanceof Pod) {
                deletePod(name);
            } else if (object instanceof NetworkPolicy) {
                client.network().v1().networkPolicies().inNamespace(namespace).withName(name).delete();
            } else if (object instanceof PersistentVolumeClaim) {
                client.persistentVolumeClaims().inNamespace(namespace).withName(name).delete();
            } else {
                client.configMaps().inNamespace(namespace).withName(name).delete();
            }
        }
    }

    /** The publisher's pod and Secret, for a publication that is called off. */
    void withdrawPublisher(String runId) {
        deletePod(UnitNames.publisherPod(runId));
        deleteSecret(UnitNames.environmentSecret(runId, "publisher"));
    }

    private void deletePod(String name) {
        client.pods().inNamespace(namespace).withName(name)
                .withGracePeriod(KubernetesRunRuntime.STOP_GRACE.toSeconds()).delete();
    }

    private static boolean isMarked(ConfigMap anchor) {
        return anchor.getMetadata().getAnnotations() != null
                && CANCELLED.equals(anchor.getMetadata().getAnnotations().get(CANCELLED_ANNOTATION));
    }

    private static List<String> names(List<HasMetadata> objects) {
        return objects.stream().map(object -> object.getClass().getSimpleName() + "/" + object.getMetadata().getName()).toList();
    }

    private static void pause(String runId) {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while destroying the unit of run " + runId, e);
        }
    }
}
