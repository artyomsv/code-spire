package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The held builds of this arm. A held unit's anchor carries its publication binding from the moment it is created
 * ({@link UnitNames#HOLD_KEY}). Once parked, the unit is that anchor and the claim with the agent's work, and nothing
 * else: no pod, no Secret, no policy. A permit makes one publisher pod ({@link HeldPublication}); only a release with
 * the right binding removes the unit.
 */
final class HeldUnits {
    static final String NOT_THIS_BINDING = "The retained resources do not match the publication binding";
    static final String CHECKPOINT_GONE = "the checkpoint this build starts from is gone: run ";
    static final String HELD = "Publication is held; ordinary teardown cannot discard run ";
    static final String WRONG_RUN = "A publication must name its retained run";

    private final KubernetesClient client;
    private final String namespace;
    private final UnitAnchor anchors;
    private final UnitTeardown teardown;
    private final HeldPublication publication;
    private final HandoffStore handoff;

    HeldUnits(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.namespace = config.namespace();
        this.handoff = handoff;
        this.anchors = new UnitAnchor(client, config.namespace());
        this.teardown = new UnitTeardown(client, config.namespace());
        this.publication = new HeldPublication(client, config, handoff);
    }

    /** Read from the cluster, never from this worker's memory. False for a unit that is gone. */
    boolean isHeld(String runId) {
        return anchors.read(runId).filter(UnitAnchor::isHeld).isPresent();
    }

    /** False for a parked build, and while the only pod at work is the publisher of a permit, which no cancel stops. */
    boolean hasPodAtWork(String runId) {
        try {
            boolean hasPermit = anchors.read(runId).flatMap(UnitAnchor::permitOf).isPresent();
            List<Pod> pods = client.pods().inNamespace(namespace)
                    .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems();
            return StoppablePods.isOneAtWork(pods, new StoppablePods.UnitOfRun(runId, hasPermit));
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("read of the pods of run " + runId, refused);
        }
    }

    /** A held unit goes only through {@link #release} with its binding. */
    void requireNotHeld(String runId) {
        if (isHeld(runId)) {
            throw new IllegalStateException(HELD + runId);
        }
    }

    /**
     * A parked unit is found by its anchor alone, so the anchor must still be held and the claim with the agent's work
     * must still be there. An API fault is thrown, never read as a missing checkpoint.
     */
    boolean keepsItsWork(String runId) {
        try {
            return isHeld(runId) && handoff.isKept(runId);
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("read of the checkpoint of run " + runId, refused);
        }
    }

    void requireCheckpoint(String previousRun) {
        if (!keepsItsWork(previousRun)) {
            throw UnitNotStartedException.runtime(CHECKPOINT_GONE + previousRun);
        }
    }

    /** The unit's anchor, when it carries exactly this binding. A unit that is gone matches none. */
    ConfigMap requireHeld(RunHandle handle, PublicationKey binding) {
        Objects.requireNonNull(binding, "binding");
        return anchors.read(handle.runId())
                .filter(anchor -> UnitAnchor.holdOf(anchor).filter(binding.value()::equals).isPresent())
                .orElseThrow(() -> new IllegalStateException(NOT_THIS_BINDING));
    }

    /** Every pod, Secret and policy of the unit goes; an object that stays, or a refused delete, throws. */
    void park(String runId) {
        try {
            teardown.park(runId);
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("park of run " + runId, refused);
        }
    }

<<<<<<< HEAD
    Finalization publish(Request request, Consumer<String> lines, BooleanSupplier mayStart) {
        if (request.publication().publisher().environment().containsKey("SPIRE_OBSERVE_HEAD")
                && anchors.read(request.handle().runId()).isEmpty())
            return publication.replay(request.handle().runId(), lines);
        ConfigMap anchor = requireHeld(request.handle(), request.binding());
        return publication.publish(new HeldPublication.Permit(anchor, request.permitId(), request.publication()),
                lines, mayStart);
=======
    Finalization publish(RunHandle handle, HeldPublish publish) {
        if (!handle.runId().equals(publish.publication().runId())) {
            throw new IllegalArgumentException(WRONG_RUN);
        }
        ConfigMap anchor = requireHeld(handle, publish.binding());
        return publication.publish(new HeldPublication.Permit(anchor, publish.permitId(), publish.publication()),
                publish.lines(), publish.start());
    }

    /** Frees the disk of a parked unit. The anchor with its hold stays, so the unit is still found and still held. */
    boolean dropWork(RunHandle handle, PublicationKey binding) {
        requireHeld(handle, binding);
        try {
            return handoff.remove(handle.runId());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("removal of the kept work of run " + handle.runId(), refused);
        }
    }

    void takeBack(RunHandle handle, PublicationKey binding, UUID permitId) {
        ConfigMap anchor = requireHeld(handle, binding);
        try {
            publication.takeBack(handle.runId(), anchor, permitId);
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("take-back of the permit of run " + handle.runId(), refused);
        }
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    void reconcile(Request request, Consumer<String> lines) {
        if (anchors.read(request.handle().runId()).isEmpty()) {
            publication.standalone(request.publication(), lines);
            return;
        }
        ConfigMap anchor = requireHeld(request.handle(), request.binding());
        publication.reconcile(new HeldPublication.Permit(anchor, request.permitId(), request.publication()), lines);
    }

    /** The anchor goes, and the claim with it. */
    void release(RunHandle handle, PublicationKey binding) {
        requireHeld(handle, binding);
        try {
            teardown.destroy(handle.runId());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("release of the held run " + handle.runId(), refused);
        }
    }
}
