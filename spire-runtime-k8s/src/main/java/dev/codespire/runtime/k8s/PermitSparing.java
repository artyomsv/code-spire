package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.Set;

/**
 * What a cancel leaves of a held build whose anchor carries a permit. The publisher pod stays on a sweep: at work it may be
 * pushing, and ended its log is the one record of whether it pushed. Its Secret stays only while that pod is at work. A
 * pod that has ended, or that was never made by a worker that died first, needs no credential, and nothing else would
 * delete it before the build is released.
 */
record PermitSparing(KubernetesClient client, String namespace) {
    enum Reason { EXPLICIT, WATCHDOG }
    static final String REVIEW_REPAIR = "dev.codespire/review-repair";

    Set<String> of(String runId, Reason reason, io.fabric8.kubernetes.api.model.ConfigMap anchor) {
        if (anchor == null || UnitAnchor.permitOf(anchor).isEmpty()) return Set.of();
        String pod = UnitNames.publisherPod(runId);
        String secret = UnitNames.environmentSecret(runId, "publisher");
        try {
            Pod publisher = client.pods().inNamespace(namespace).withName(pod).get();
            boolean atWork = publisher != null && !UnitOutcome.hasEnded(publisher);
            // A retrying publisher could write again. Explicit cancellation terminates it.
            // Its result can be recovered by a read-only probe if the log disappears.
            if (reason == Reason.EXPLICIT && atWork && "1".equals(publisher.getMetadata().getAnnotations().get(REVIEW_REPAIR))) {
                return Set.of();
            }
            return atWork ? Set.of(pod, secret) : Set.of(pod);
        } catch (KubernetesClientException unreadable) {
            return Set.of(pod, secret);
        }
    }
}
