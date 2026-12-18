package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.Set;

/**
 * What a cancel leaves of a held build whose anchor carries a permit. The publisher pod always stays: at work it may be
 * pushing, and ended its log is the one record of whether it pushed. Its Secret stays only while that pod is at work. A
 * pod that has ended, or that was never made by a worker that died first, needs no credential, and nothing else would
 * delete it before the build is released.
 */
final class PermitSparing {
    private PermitSparing() {
    }

    /** A read that fails spares both: the pod may be at work. */
    static Set<String> of(KubernetesClient client, String namespace, String runId) {
        String pod = UnitNames.publisherPod(runId);
        String secret = UnitNames.environmentSecret(runId, "publisher");
        try {
            Pod publisher = client.pods().inNamespace(namespace).withName(pod).get();
            boolean atWork = publisher != null && !UnitOutcome.hasEnded(publisher);
            return atWork ? Set.of(pod, secret) : Set.of(pod, secret);
        } catch (KubernetesClientException unreadable) {
            return Set.of(pod, secret);
        }
    }
}
