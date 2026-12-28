package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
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
 * A publisher pod made once the agent's pod has ended ({@link LatePublisher}): the seal, then the publisher, which reads
 * the handoff, clones the repository for itself, gates the work and, unless it is a held build's gate, pushes it. A pod of
 * its own because a network policy selects whole pods: this one may reach the forge, and the agent's never could.
 */
final class PublisherPod {

    static final String PUBLISHER = UnitPod.PUBLISHER;

    static final String AGENT_ENDED = "--agent-ended";

    static final String TMP_VOLUME = "publisher-tmp";

    private static final long TERMINATION_GRACE_SECONDS = 30;

    /** The run worker gives this cap to every container that reads a bundle. */
    private static final long LARGEST_BUNDLE_BYTES = 256L << 20;

    /**
     * What a container needs beside its clone to send a build to a build store, or to read one there. A reader has at most
     * the encrypted copy and the bundle at once, and the bundle and its import. A gate works in two phases, and the first removes
     * its files before the second starts. The proof has a copy of the bundle and the repository that it rebuilds from it.
     * The upload has a copy of the bundle and the encrypted copy. So each phase needs about two bundles. The other two are
     * for the proof: git adds objects of the base to a rebuilt pack. A pod over its limit is evicted, so this limit is
     * generous; it reserves nothing on the node.
     */
    static final long STORE_SCRATCH_BYTES = 4 * LARGEST_BUNDLE_BYTES + (16L << 20);

    private PublisherPod() {
    }

    static Pod of(UnitContext unit, HandoffStore handoff) {
        return of(unit, handoff, LatePublisher.PUSH);
    }

    static Pod of(UnitContext unit, HandoffStore handoff, LatePublisher kind) {
        RunUnitSpec spec = unit.spec();
        KubernetesRuntimeConfig config = unit.config();
        var metadata = PodSupport.metadata(kind.podName(spec.runId()), kind.role(), unit);
        if (kind == LatePublisher.PERMITTED && "1".equals(spec.publisher().environment().get("SPIRE_REVIEW_FIX"))) {
            metadata = new io.fabric8.kubernetes.api.model.ObjectMetaBuilder(metadata)
                    .addToAnnotations(PermitSparing.REVIEW_REPAIR, "1").build();
        }
        return new PodBuilder()
                .withMetadata(metadata)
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
                .withContainers(publisher(spec, kind))
                .withVolumes(volumes(spec, handoff, kind))
                .endSpec()
                .build();
    }

    /** As the sign-in pod's: the worker's canaries and the node's kubelet; DNS, which the policy allows, as control. */
    private static Container seal(KubernetesRuntimeConfig config) {
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        return PodSupport.seal(canaries, config.dnsAddress(), config);
    }

    private static Container publisher(RunUnitSpec spec, LatePublisher kind) {
        ContainerSpec publisher = spec.publisher();
        List<String> arguments = new ArrayList<>(publisher.argv());
        arguments.addAll(kind.arguments());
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
    private static List<Volume> volumes(RunUnitSpec spec, HandoffStore handoff, LatePublisher kind) {
        List<Volume> volumes = new ArrayList<>();
        for (Mount mount : spec.publisher().mounts()) {
            volumes.add(handoff.reader(spec.runId(), mount.volume()));
        }
        boolean usesAStore = kind == LatePublisher.GATE || StoreLink.isIn(spec.publisher());
        long scratch = usesAStore ? spec.diskBytes() + STORE_SCRATCH_BYTES : spec.diskBytes();
        volumes.add(PodSupport.diskEmptyDir(TMP_VOLUME, new Quantity(String.valueOf(scratch))));
        return volumes;
    }
}
