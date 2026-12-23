package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Finds and removes what verify attempts leave in the cluster. Everything is listed by the unit's label and told apart
 * by the attempt's label; the Secrets are deleted by name, because the arm may not list or read one.
 *
 * <p>The pods go first and are waited for: a pod that still runs holds its claim, and the prepare pod reads its Secret.
 */
final class VerifyObjects {
    /** How long a removal waits for the last object to leave the listings. */
    static final Duration REMOVE_WAIT = Duration.ofSeconds(60);
    /** How long the delete of the prepare credential is tried again on a transient fault. */
    static final Duration DROP_SECRET = Duration.ofSeconds(10);
    private static final Duration POLL = Duration.ofMillis(500);
    private final KubernetesClient client;
    private final String namespace;
    private final UnitTeardown teardown;

    VerifyObjects(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
        this.teardown = new UnitTeardown(client, namespace);
    }

    /** Every pod, policy and claim of the unit's verify attempts; of one attempt when {@code attempt} is not null. */
    List<HasMetadata> listed(String runId, String attempt) {
        String digest = UnitNames.digest(runId);
        List<HasMetadata> all = new ArrayList<>();
        all.addAll(client.pods().inNamespace(namespace).withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        all.addAll(client.network().v1().networkPolicies().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        all.addAll(client.persistentVolumeClaims().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, digest).list().getItems());
        List<HasMetadata> ofVerify = new ArrayList<>();
        for (HasMetadata object : all) {
            String its = VerifyNames.attemptOf(object);
            if (its != null && (attempt == null || attempt.equals(its))) {
                ofVerify.add(object);
            }
        }
        return ofVerify;
    }

    /**
     * Removes the attempt's objects, or every attempt's when {@code attempt} is null, with their Secrets. Returns
     * once none is listed. An absent object is already removed, so a second call does nothing.
     *
     * @throws RuntimeCallFailedException when a delete is refused, or an object stays past {@link #REMOVE_WAIT}
     */
    void remove(String runId, String attempt) {
        try {
            until(() -> removedOnce(runId, attempt),
                    () -> "a verify of run " + runId + " left " + names(listed(runId, attempt)));
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("removal of a verify of run " + runId, refused);
        }
    }

    /** One pass: the pods first, and only when none is listed the rest. @return whether nothing is left */
    private boolean removedOnce(String runId, String attempt) {
        List<HasMetadata> left = listed(runId, attempt);
        List<HasMetadata> pods = left.stream().filter(Pod.class::isInstance).toList();
        if (!pods.isEmpty()) {
            deleteEach(pods);
            return false;
        }
        // No pod is left, so nothing reads a Secret or holds a claim. The claims go last: they name the attempts.
        for (String secret : secretsOf(runId, attempt)) {
            teardown.deleteSecret(secret);
        }
        deleteEach(left);
        return left.isEmpty();
    }

    private List<String> secretsOf(String runId, String attempt) {
        return attempt == null ? new VerifySecrets(client, namespace).ofVerifies(runId) : VerifySecrets.ofOne(runId, attempt);
    }

    /**
     * After the prepare container has ended, and before any pod runs the agent's code: the Secret with the forge
     * credential, then the prepare pod and its policy, until neither is listed. A delete of the Secret that the API
     * server accepts is the proof that it is gone: the arm may not read one.
     *
     * @throws RuntimeCallFailedException when one of them stays; no check may run then
     */
    void removePrepare(VerifyUnit unit) {
        String runId = unit.runId();
        TransientReads.within(() -> secretDeleted(unit), System.nanoTime() + DROP_SECRET.toNanos(),
                "could not delete the prepare credential of run " + runId);
        try {
            until(() -> prepareGone(unit),
                    () -> "the prepare pod of run " + runId + " left " + names(ofPrepare(unit)));
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("removal of the prepare pod of run " + runId, refused);
        }
    }

    private Boolean secretDeleted(VerifyUnit unit) {
        teardown.deleteSecret(VerifyNames.secret(unit.runId(), unit.attemptId()));
        return Boolean.TRUE;
    }

    private boolean prepareGone(VerifyUnit unit) {
        List<HasMetadata> left = ofPrepare(unit);
        deleteEach(left);
        return left.isEmpty();
    }

    /** The prepare pod and its policy, as far as they are still listed. */
    private List<HasMetadata> ofPrepare(VerifyUnit unit) {
        String pod = unit.preparePod();
        String policy = VerifyNames.policyOf(pod);
        return listed(unit.runId(), VerifyNames.attempt(unit.attemptId())).stream()
                .filter(object -> isNamed(object, pod, policy)).toList();
    }

    private static boolean isNamed(HasMetadata object, String first, String second) {
        String name = object.getMetadata().getName();
        return name.equals(first) || name.equals(second);
    }

    /** Asks {@code gone} again each half second until it says yes, for at most {@link #REMOVE_WAIT}. */
    private void until(BooleanSupplier gone, Supplier<String> whatStays) {
        long deadline = System.nanoTime() + REMOVE_WAIT.toNanos();
        while (!gone.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new RuntimeCallFailedException(whatStays.get() + " in " + namespace + " after " + REMOVE_WAIT);
            }
            pause();
        }
    }

    /** An object already being deleted is left to finish. */
    private void deleteEach(List<HasMetadata> objects) {
        for (HasMetadata object : objects) {
            if (object.getMetadata().getDeletionTimestamp() != null) {
                continue;
            }
            String name = object.getMetadata().getName();
            if (object instanceof Pod) {
                client.pods().inNamespace(namespace).withName(name)
                        .withGracePeriod(KubernetesRunRuntime.STOP_GRACE.toSeconds()).delete();
            } else if (object instanceof PersistentVolumeClaim) {
                client.persistentVolumeClaims().inNamespace(namespace).withName(name).delete();
            } else {
                client.network().v1().networkPolicies().inNamespace(namespace).withName(name).delete();
            }
        }
    }

    private static List<String> names(List<HasMetadata> objects) {
        return objects.stream().map(object -> object.getKind() + "/" + object.getMetadata().getName()).toList();
    }

    private static void pause() {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException("interrupted while removing the objects of a verify");
        }
    }
}
