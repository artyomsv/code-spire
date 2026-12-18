package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodSpecBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMount;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The two pods of a verify attempt, its claim and its one Secret. The prepare pod holds the forge credential and runs
 * nothing the agent wrote; the checks pod runs the agent's code and holds nothing: no Secret, no token, no handoff. They
 * share the claim, one after the other, never at once.
 *
 * <p>The checks are init containers and the last check is the pod's container: the kubelet runs init containers in
 * order and stops at the first that fails, which is what a verify asks for.
 */
final class VerifyPods {
    private static final String ONE_NODE_AT_A_TIME = "ReadWriteOnce";
    private final HandoffStore handoff;

    VerifyPods(HandoffStore handoff) {
        this.handoff = handoff;
    }

    /** The disk the checkpoint is rebuilt on; the run disk's class, the verify spec's size. */
    static PersistentVolumeClaim claim(VerifyUnit unit) {
        String storageClass = unit.config().publish().storageClass();
        return new PersistentVolumeClaimBuilder()
                .withMetadata(unit.metadata(VerifyNames.claim(unit.runId(), unit.attemptId()), VerifyNames.CLAIM_ROLE))
                .withNewSpec()
                .withAccessModes(ONE_NODE_AT_A_TIME)
                .withStorageClassName(storageClass.isEmpty() ? null : storageClass)
                .withNewResources()
                .addToRequests("storage", new Quantity(String.valueOf(unit.spec().diskBytes())))
                .endResources()
                .endSpec()
                .build();
    }

    /** The prepare container's whole environment: its own, and what the deployment adds to every container. */
    static Secret secret(VerifyUnit unit) {
        Map<String, String> environment = new LinkedHashMap<>(unit.spec().prepare().environment());
        environment.putAll(unit.spec().enterprise().environment());
        return UnitSecrets.environment(
                unit.metadata(VerifyNames.secret(unit.runId()), UnitSecrets.SECRET_ROLE), environment);
    }

    /** @param deadlineSeconds what is left of the verify's one time limit */
    Pod prepare(VerifyUnit unit, long deadlineSeconds) {
        KubernetesRuntimeConfig config = unit.config();
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        return new PodBuilder()
                .withMetadata(unit.metadata(unit.preparePod(), VerifyNames.PREPARE_ROLE))
                .withSpec(hardened(deadlineSeconds)
                        .withInitContainers(PodSupport.seal(canaries, config.dnsAddress(), config))
                        .withContainers(prepareContainer(unit))
                        .withVolumes(handoff.reader(unit.runId(), VerifyUnitSpec.HANDOFF), workspace(unit),
                                PodSupport.diskEmptyDir(VerifyNames.TMP_VOLUME, sizeOf(unit)))
                        .build())
                .build();
    }

    /** The handoff is read-only whatever the spec says; the clone and the checkpoint go to the claim. */
    private static Container prepareContainer(VerifyUnit unit) {
        ContainerSpec prepare = unit.spec().prepare();
        List<VolumeMount> mounts = new ArrayList<>();
        for (Mount mount : prepare.mounts()) {
            boolean isHandoff = VerifyUnitSpec.HANDOFF.equals(mount.volume());
            mounts.add(isHandoff ? PodSupport.readOnlyMount(VerifyUnitSpec.HANDOFF, mount.path())
                    : PodSupport.writableMount(VerifyNames.WORKSPACE_VOLUME, mount.path()));
        }
        mounts.add(PodSupport.writableMount(VerifyNames.TMP_VOLUME, PodSupport.TMP_PATH));
        ContainerBuilder builder = PodSupport.fromSpec(VerifyNames.PREPARE, prepare, ContainerResources.pushingPublisher())
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(mounts);
        return PodSupport.withEnvironmentSecret(builder, VerifyNames.secret(unit.runId())).build();
    }

    /**
     * The checks pod's seal also probes the API server, as the agent's pod does: this pod runs the agent's code.
     *
     * @param deadlineSeconds what is left of the verify's one time limit
     */
    Pod checks(VerifyUnit unit, long deadlineSeconds) {
        KubernetesRuntimeConfig config = unit.config();
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.add(config.apiCanary());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        List<Container> inits = new ArrayList<>();
        inits.add(PodSupport.seal(canaries, config.dnsAddress(), config));
        int last = unit.spec().checks().size() - 1;
        for (int index = 0; index < last; index++) {
            inits.add(check(unit, index));
        }
        return new PodBuilder()
                .withMetadata(unit.metadata(unit.checksPod(), VerifyNames.CHECKS_ROLE))
                .withSpec(hardened(deadlineSeconds)
                        .withInitContainers(inits)
                        .withContainers(check(unit, last))
                        .withVolumes(workspace(unit),
                                PodSupport.memoryEmptyDir(VerifyNames.TMP_VOLUME, sizeOf(unit)))
                        .build())
                .build();
    }

    /** The command as the operator typed it, in the checked-out tree, with the claim and a memory /tmp and nothing else. */
    private static Container check(VerifyUnit unit, int index) {
        ContainerSpec check = unit.spec().checks().get(index);
        return PodSupport.fromSpec(VerifyNames.check(index), check, ContainerResources.check(unit.spec(), unit.config()))
                .withWorkingDir(VerifyUnitSpec.WORKSPACE_PATH)
                .withEnv(environmentOf(check))
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(PodSupport.writableMount(VerifyNames.WORKSPACE_VOLUME, VerifyUnitSpec.WORKSPACE_PATH),
                        PodSupport.writableMount(VerifyNames.TMP_VOLUME, PodSupport.TMP_PATH))
                .build();
    }

    /**
     * Plain values, never a Secret: the spec refuses a check whose variable could carry a credential. Git's safe
     * directory is added because the claim's root belongs to root, and git refuses a tree whose owner is another user.
     * It cannot ride on the spec, whose guard refuses a name with KEY in it.
     */
    static List<EnvVar> environmentOf(ContainerSpec check) {
        Map<String, String> environment = new LinkedHashMap<>(check.environment());
        if (!environment.containsKey(GitSafeDirectories.COUNT)) {
            environment.put(GitSafeDirectories.COUNT, "1");
            environment.put(GitSafeDirectories.KEY_PREFIX + 0, GitSafeDirectories.SAFE_DIRECTORY);
            environment.put(GitSafeDirectories.VALUE_PREFIX + 0, VerifyUnitSpec.WORKSPACE_PATH);
        }
        List<EnvVar> variables = new ArrayList<>();
        environment.forEach((name, value) -> variables.add(new EnvVarBuilder().withName(name).withValue(value).build()));
        return variables;
    }

    /** What both pods share: no token, no restart, the disk's group, the deadline, away from the control plane. */
    private static PodSpecBuilder hardened(long deadlineSeconds) {
        return new PodSpecBuilder()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withShareProcessNamespace(false)
                .withSecurityContext(PodSupport.podSecurityWithDisk())
                .withActiveDeadlineSeconds(Math.max(1, deadlineSeconds))
                .withTerminationGracePeriodSeconds(KubernetesRunRuntime.STOP_GRACE.toSeconds())
                .withNewAffinity().withNodeAffinity(NodePlacement.awayFromControlPlane()).endAffinity();
    }

    private static Volume workspace(VerifyUnit unit) {
        return new VolumeBuilder().withName(VerifyNames.WORKSPACE_VOLUME)
                .withNewPersistentVolumeClaim().withClaimName(VerifyNames.claim(unit.runId(), unit.attemptId()))
                .endPersistentVolumeClaim()
                .build();
    }

    private static Quantity sizeOf(VerifyUnit unit) {
        return new Quantity(String.valueOf(unit.spec().diskBytes()));
    }
}
