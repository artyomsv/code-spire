package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.DeleteOptions;
import io.fabric8.kubernetes.api.model.DeleteOptionsBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * What the sign-in arm deletes. A destroy removes its own sign-in by name. A failed start removes the pod and the
 * policy it created, and nothing else: each delete carries the created object's uid as a precondition, so a pod of the
 * same name that a redelivered start created in the meantime is refused by the API server (409) and stays. fabric8's
 * delete takes no uid precondition, so that delete is a raw request with the same verb the Role grants.
 */
final class SignInStartCleanup {

    static final int HTTP_NOT_FOUND = 404;

    static final int HTTP_CONFLICT = 409;

    private static final String DELETE = "DELETE";

    private static final Logger LOG = LoggerFactory.getLogger(SignInStartCleanup.class);

    private static final String POD_FIELD = "signInPod";

    private static final String ANSWER_FIELD = "apiAnswer";

    private final KubernetesClient client;

    private final String namespace;

    /** What one start created: its pod, and its policy or null when that create did not answer. */
    record Made(Pod pod, NetworkPolicy policy) {
    }

    SignInStartCleanup(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * Deletes what the start made. An interrupted start still removes: fabric8's blocking calls fail at once on an
     * interrupted thread, so the flag is cleared for the deletes and set again after them.
     */
    void remove(Made made) {
        boolean interrupted = Thread.interrupted();
        try {
            deleteIfSame("/api/v1/namespaces/" + namespace + "/pods/", made.pod());
            if (made.policy() != null) {
                deleteIfSame("/apis/networking.k8s.io/v1/namespaces/" + namespace + "/networkpolicies/", made.policy());
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** The pod at once and its policy by name, for a sign-in this worker owns; a failed delete is logged. */
    void removeOwned(String podName) {
        try {
            client.pods().inNamespace(namespace).withName(podName).withGracePeriod(0).delete();
        } catch (KubernetesClientException refused) {
            log("could not delete a sign-in pod", podName, refused);
        }
        try {
            client.network().v1().networkPolicies().inNamespace(namespace).withName(podName).delete();
        } catch (KubernetesClientException refused) {
            log("could not delete a sign-in pod's policy; the pod's deletion removes it", podName, refused);
        }
    }

    /** The uid precondition and no grace: what a start made and must not keep. */
    static DeleteOptions sameObjectAtOnce(HasMetadata created) {
        return new DeleteOptionsBuilder()
                .withGracePeriodSeconds(0L)
                .withNewPreconditions().withUid(created.getMetadata().getUid()).endPreconditions()
                .build();
    }

    private void deleteIfSame(String collection, HasMetadata created) {
        String name = created.getMetadata().getName();
        try {
            client.raw(collection + name, DELETE, sameObjectAtOnce(created));
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HTTP_NOT_FOUND) {
                return;
            }
            log(refused.getCode() == HTTP_CONFLICT
                    ? "a sign-in object of this name belongs to another start; it is left alone"
                    : "could not delete a sign-in object a failed start made", name, refused);
        }
    }

    private static void log(String message, String name, KubernetesClientException refused) {
        try (MDC.MDCCloseable pod = MDC.putCloseable(POD_FIELD, name);
                MDC.MDCCloseable answer = MDC.putCloseable(ANSWER_FIELD, ApiServerFault.describe(refused))) {
            LOG.warn(message);
        }
    }
}
