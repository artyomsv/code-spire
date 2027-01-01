package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Finds the Secrets of a unit's verify attempts. Each attempt has its own, so a late removal of one attempt cannot take
 * the credential of the next. The arm may delete a Secret by name and may not list one, so the attempts are read from
 * their claims: an attempt's claim is made before its Secrets and is deleted after them.
 */
final class VerifySecrets {
    private final KubernetesClient client;
    private final String namespace;

    VerifySecrets(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * Every Secret that one attempt can have, by the attempt's label. Each removal reads this list, and the arm may not
     * list a Secret: one that is not named here stays until the build is released.
     */
    static List<String> of(String runId, String attempt) {
        return List.of(VerifyNames.secretOf(runId, attempt), VerifyNames.webSecretOf(runId, attempt),
                VerifyNames.pullSecretOf(runId, attempt));
    }

    /** As {@link #of}, with the two names that all attempts shared up to 0.3.6: the attempt may be from that time. */
    static List<String> ofOne(String runId, String attempt) {
        List<String> names = new ArrayList<>(of(runId, attempt));
        names.addAll(UnitNames.sharedVerifySecrets(runId));
        return List.copyOf(names);
    }

    /**
     * Every Secret the unit may have, its verify attempts' included.
     *
     * @throws KubernetesClientException when the claims cannot be listed
     */
    List<String> ofUnit(String runId) {
        List<String> names = new ArrayList<>(UnitNames.everySecretName(runId));
        names.addAll(ofVerifies(runId));
        return List.copyOf(names);
    }

    /** As {@link #ofUnit}, for a caller that goes on: a failed listing reaches {@code fault} and hides no other name. */
    List<String> ofUnit(String runId, Consumer<String> fault) {
        try {
            return ofUnit(runId);
        } catch (KubernetesClientException unlisted) {
            fault.accept("the Secrets of its verifies: " + ApiServerFault.describe(unlisted));
            List<String> known = new ArrayList<>(UnitNames.everySecretName(runId));
            known.addAll(UnitNames.sharedVerifySecrets(runId));
            return List.copyOf(known);
        }
    }

    /** The Secrets of every verify attempt, and the two names that all attempts shared up to 0.3.6. */
    List<String> ofVerifies(String runId) {
        List<String> names = new ArrayList<>(UnitNames.sharedVerifySecrets(runId));
        for (PersistentVolumeClaim claim : client.persistentVolumeClaims().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems()) {
            String attempt = VerifyNames.attemptOf(claim);
            if (attempt != null) {
                names.addAll(of(runId, attempt));
            }
        }
        return names;
    }
}
