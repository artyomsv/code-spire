package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Volume;
import java.util.Optional;

/**
 * Where a pushing unit's handoff lives between the agent's pod, which writes it, and the publisher's pod, which reads it
 * after the agent's is gone. The one seam between the arm and that place: {@link DiskHandoff} today, an object store
 * later. What it creates carries the unit's labels and owner, so the unit's teardown removes it.
 */
interface HandoffStore {

    /** Creates what the run needs, before any pod of it. */
    void create(String runId, OwnerReference anchor);

    /** {@link #create} for a held build: what it creates says so, because it outlives every pod of the unit. */
    void createHeld(String runId, OwnerReference anchor);

    /** The volume the agent's pod mounts under {@code volumeName}. */
    Volume writer(String runId, String volumeName);

    /** The volume the publisher's pod mounts under {@code volumeName}; its mount is read-only. */
    Volume reader(String runId, String volumeName);

    /**
     * Removes the run's handoff and nothing else of the unit. Idempotent.
     *
     * @return whether it is gone, or is certain to go
     */
    boolean remove(String runId);

    /** Whether the run's handoff is still there to read: false once it is gone or is being removed. */
    boolean isKept(String runId);

    /** The node that the scheduler has chosen for what {@link #writer} mounts, if it has: the agent's pod must go there. */
    Optional<String> nodeOf(String runId);
}
