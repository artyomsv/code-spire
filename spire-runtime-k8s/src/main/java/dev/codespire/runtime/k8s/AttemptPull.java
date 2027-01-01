package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import java.util.List;

/**
 * What the API server's own answers say about one verify attempt, for the pull of its images.
 *
 * @param claim        the attempt's claim, as the owner of its login
 * @param ofTheAccount the pull Secrets that each pod of the service account gets while it names none itself
 */
record AttemptPull(OwnerReference claim, List<LocalObjectReference> ofTheAccount) {

    AttemptPull {
        ofTheAccount = List.copyOf(ofTheAccount);
    }

    /**
     * @param claim   as the API server made it
     * @param prepare as the API server made it: that pod names no pull Secret, so each one in it is from the service account.
     *                So nobody has to read that account, and the run worker may not
     */
    static AttemptPull of(PersistentVolumeClaim claim, Pod prepare) {
        OwnerReference owner = new OwnerReferenceBuilder()
                .withApiVersion("v1")
                .withKind("PersistentVolumeClaim")
                .withName(claim.getMetadata().getName())
                .withUid(claim.getMetadata().getUid())
                .build();
        return new AttemptPull(owner, prepare.getSpec().getImagePullSecrets());
    }
}
