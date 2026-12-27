package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The handoff on a disk of its own: one ReadWriteOnce claim per run. That mode is enough, because the publisher's pod is
 * made only once the agent's has ended, and it is the one mode every storage class has.
 */
class DiskHandoff implements HandoffStore {

    static final String CLAIM_ROLE = "handoff";
    static final String HELD = "true";
    static final String LOST = "Lost";
    static final String SELECTED_NODE = "volume.kubernetes.io/selected-node";

    private static final String ONE_NODE_AT_A_TIME = "ReadWriteOnce";

    private final KubernetesClient client;

    private final String namespace;

    private final PublishSettings settings;

    DiskHandoff(KubernetesClient client, String namespace, PublishSettings settings) {
        this.client = client;
        this.namespace = namespace;
        this.settings = settings;
    }

    @Override
    public void create(String runId, OwnerReference anchor) {
        client.persistentVolumeClaims().inNamespace(namespace).resource(claim(runId, anchor)).create();
    }

    @Override
    public void createHeld(String runId, OwnerReference anchor) {
        client.persistentVolumeClaims().inNamespace(namespace).resource(heldClaim(runId, anchor)).create();
    }

    /** The claim of a held build: an operator who lists the claims sees which ones wait for a permit. */
    PersistentVolumeClaim heldClaim(String runId, OwnerReference anchor) {
        PersistentVolumeClaim claim = claim(runId, anchor);
        Map<String, String> labels = new LinkedHashMap<>(claim.getMetadata().getLabels());
        labels.put(UnitNames.HOLD_KEY, HELD);
        claim.getMetadata().setLabels(labels);
        return claim;
    }

    @Override
    public Volume writer(String runId, String volumeName) {
        return volume(runId, volumeName);
    }

    /** The claim is mounted read-only by the container, not here: a read-only claim is refused by some drivers. */
    @Override
    public Volume reader(String runId, String volumeName) {
        return volume(runId, volumeName);
    }

    /**
     * Listed by label, because the run worker's Role has no {@code get} on claims. A claim with a deletion time is
     * going: a pod that asks for it waits for a volume that never comes.
     */
    @Override
    public boolean isKept(String runId) {
        return claimsOf(runId).stream().anyMatch(DiskHandoff::stays);
    }

    /**
     * By the scheduler's own mark, and not by a volume that is bound: a class that binds at once gives a claim its volume
     * before any pod asks for it. The mark goes away when the disk cannot be made on that node.
     */
    @Override
    public Optional<String> nodeOf(String runId) {
        return claimsOf(runId).stream().map(claim -> claim.getMetadata().getAnnotations())
                .filter(annotations -> annotations != null && annotations.get(SELECTED_NODE) != null)
                .map(annotations -> annotations.get(SELECTED_NODE)).findFirst();
    }

    /**
     * A claim that is going counts as gone, because no pod of a parked unit holds it. One whose volume is lost does not:
     * it is still an object that must go.
     */
    @Override
    public boolean remove(String runId) {
        for (PersistentVolumeClaim claim : claimsOf(runId)) {
            client.persistentVolumeClaims().inNamespace(namespace).withName(claim.getMetadata().getName()).delete();
        }
        return claimsOf(runId).stream().allMatch(claim -> claim.getMetadata().getDeletionTimestamp() != null);
    }

    /** By the role too: a check of the same unit has a claim of its own, and the check's credential is found through it. */
    private List<PersistentVolumeClaim> claimsOf(String runId) {
        return client.persistentVolumeClaims().inNamespace(namespace)
                .withLabels(UnitNames.labels(runId, CLAIM_ROLE)).list().getItems();
    }

    /**
     * A claim that is being deleted is still listed while a pod or a finalizer holds it, and a claim whose volume is
     * gone stays listed as lost: neither can be mounted again.
     */
    static boolean stays(PersistentVolumeClaim claim) {
        boolean lost = claim.getStatus() != null && LOST.equals(claim.getStatus().getPhase());
        return claim.getMetadata().getDeletionTimestamp() == null && !lost;
    }

    /** An empty class leaves the field out: an empty string would mean "no class" and never bind. */
    PersistentVolumeClaim claim(String runId, OwnerReference anchor) {
        return new PersistentVolumeClaimBuilder()
                .withNewMetadata()
                .withName(UnitNames.handoffClaim(runId))
                .withNamespace(namespace)
                .withLabels(UnitNames.labels(runId, CLAIM_ROLE))
                .withOwnerReferences(anchor)
                .endMetadata()
                .withNewSpec()
                .withAccessModes(ONE_NODE_AT_A_TIME)
                .withStorageClassName(settings.storageClass().isEmpty() ? null : settings.storageClass())
                .withNewResources().addToRequests("storage", new Quantity(settings.diskSize())).endResources()
                .endSpec()
                .build();
    }

    private static Volume volume(String runId, String volumeName) {
        return new VolumeBuilder().withName(volumeName)
                .withNewPersistentVolumeClaim().withClaimName(UnitNames.handoffClaim(runId)).endPersistentVolumeClaim()
                .build();
    }
}
