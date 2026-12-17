package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import java.util.ArrayList;
import java.util.List;

/**
 * Pod B of a unit that pushes, made once the agent's pod has ended: the seal, then the publisher, which reads the
 * handoff, clones the repository for itself, gates the work and pushes it. A pod of its own because a network policy
 * selects whole pods: this one may reach the forge, and the agent's never could.
 */
final class PublisherPod {

    static final String PUBLISHER = UnitPod.PUBLISHER;

    static final String AGENT_ENDED = "--agent-ended";

    static final String TMP_VOLUME = "publisher-tmp";

    private static final long TERMINATION_GRACE_SECONDS = 30;

    private PublisherPod() {
    }

    static Pod of(UnitContext unit, HandoffStore handoff) {
        RunUnitSpec spec = unit.spec();
        KubernetesRuntimeConfig config = unit.config();
        return new PodBuilder()
                .withMetadata(PodSupport.metadata(UnitNames.publisherPod(spec.runId()), UnitPolicies.PUBLISHER_ROLE, unit))
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withShareProcessNamespace(false)
                .withSecurityContext(PodSupport.podSecurityWithDisk())
                .withActiveDeadlineSeconds(config.publishWindow().toSeconds())
                .withTerminationGracePeriodSeconds(TERMINATION_GRACE_SECONDS)
                .withNewAffinity().withNodeAffinity(NodePlacement.awayFromControlPlane()).endAffinity()
                .withInitContainers(seal(config))
                .withContainers(publisher(spec))
                .withVolumes(volumes(spec, handoff))
                .endSpec()
                .build();
    }

    /** As the sign-in pod's: the worker's canaries and the node's kubelet; DNS, which the policy allows, as control. */
    private static Container seal(KubernetesRuntimeConfig config) {
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        return PodSupport.seal(canaries, config.dnsAddress(), config);
    }

    private static Container publisher(RunUnitSpec spec) {
        ContainerSpec publisher = spec.publisher();
        List<String> arguments = new ArrayList<>(publisher.argv());
        arguments.add(AGENT_ENDED);
        ContainerBuilder builder = PodSupport.fromSpec(PUBLISHER, publisher, ContainerResources.pushingPublisher())
                .withArgs(arguments)
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(mounts(publisher));
        return PodSupport.withEnvironmentSecret(builder,
                UnitNames.environmentSecret(spec.runId(), "publisher")).build();
    }

    /** Read-only whatever the spec says: this pod only reads what the agent left. */
    private static List<VolumeMount> mounts(ContainerSpec publisher) {
        List<VolumeMount> mounts = new ArrayList<>();
        for (Mount mount : publisher.mounts()) {
            mounts.add(PodSupport.readOnlyMount(mount.volume(), mount.path()));
        }
        mounts.add(PodSupport.writableMount(TMP_VOLUME, PodSupport.TMP_PATH));
        return mounts;
    }

    /** The clone goes to /tmp, on the node's disk and bounded like the unit's own volumes. */
    private static List<Volume> volumes(RunUnitSpec spec, HandoffStore handoff) {
        List<Volume> volumes = new ArrayList<>();
        for (Mount mount : spec.publisher().mounts()) {
            volumes.add(handoff.reader(spec.runId(), mount.volume()));
        }
        volumes.add(PodSupport.diskEmptyDir(TMP_VOLUME, new Quantity(String.valueOf(spec.diskBytes()))));
        return volumes;
    }
}
