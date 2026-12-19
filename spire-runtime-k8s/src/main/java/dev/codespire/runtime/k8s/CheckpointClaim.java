package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Volume;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The checkpoint a held build starts from: the handoff of another run, which is parked, so no pod holds its claim. A
 * later plan step and a retried build read it. Only the clone reads it, read-only: the agent, the gate and the
 * publisher never see another run's volume.
 *
 * <p>The claim is one node's at a time, and the unit pod must be on its proxy pod's node. So the proxy pod mounts the
 * claim too, in its seal container and in no other, and the scheduler puts it where the claim can be mounted. None of
 * its proxies can read it. No annotation of the claim is read, so every storage class works alike.
 */
final class CheckpointClaim {

    /** The pod volume of the other run's handoff; never the name of a volume of the unit's own. */
    static final String VOLUME = "checkpoint";

    /** The volume of a run that the publisher image's clone reads bundles from. */
    static final String HANDOFF = "handoff";

    static final String SEAL_PATH = "/checkpoint";

    private CheckpointClaim() {
    }

    /** The mount of another run's handoff in the clone, when the unit starts from a checkpoint. */
    static Optional<Mount> of(RunUnitSpec spec) {
        return spec.init().mounts().stream().filter(mount -> mount.run() != null).findFirst();
    }

    /**
     * Whether every mount of another run's volume is one checkpoint for the clone of a held build. Anything else is a
     * unit this arm does not know: another run's volume in an agent, a publisher or a model proxy, or two of them.
     */
    static boolean isTheOnlyForeignMount(RunUnitSpec spec) {
        List<Mount> foreign = new ArrayList<>();
        // A unit with no model proxy was refused before this is asked.
        for (ContainerSpec container : List.of(spec.init(), spec.agent(), spec.publisher(), spec.modelProxy())) {
            container.mounts().stream().filter(mount -> mount.run() != null).forEach(foreign::add);
        }
        if (foreign.isEmpty()) {
            return true;
        }
        boolean oneInTheClone = foreign.size() == 1 && of(spec).isPresent();
        return oneInTheClone && UnitRefusals.isHeld(spec) && HANDOFF.equals(foreign.getFirst().volume());
    }

    /** The proxy pod with the checkpoint in its seal container, so it is scheduled where the claim is. */
    static Pod onTheProxyPod(Pod proxy, Volume claim) {
        return new PodBuilder(proxy).editSpec()
                .editMatchingInitContainer(container -> ProxyPod.SEAL.equals(container.getName()))
                .addToVolumeMounts(PodSupport.readOnlyMount(claim.getName(), SEAL_PATH))
                .endInitContainer()
                .addToVolumes(claim)
                .endSpec().build();
    }
}
