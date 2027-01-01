package dev.codespire.runtime.k8s;

import dev.codespire.runtime.CheckProxyEnvironment;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Affinity;
import io.fabric8.kubernetes.api.model.AffinityBuilder;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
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
 * share the claim, one after the other, never at once. A login for the images of the checks is named by the checks pod
 * for the kubelet ({@link PullSecret}) and is in none of its containers.
 *
 * <p>The checks are init containers and the last check is the pod's container: the kubelet runs init containers in
 * order and stops at the first that fails, which is what a verify asks for.
 */
final class VerifyPods {
    private static final String ONE_NODE_AT_A_TIME = "ReadWriteOnce";
    private static final long WEB_MARGIN_SECONDS = 60;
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
                unit.metadata(VerifyNames.secret(unit.runId(), unit.attemptId()), UnitSecrets.SECRET_ROLE), environment);
    }

    /** The configuration of the attempt's web proxy: what its checks may open. No credential is in it. */
    static Secret webSecret(VerifyUnit unit) {
        return UnitSecrets.environment(
                unit.metadata(VerifyNames.webSecret(unit.runId(), unit.attemptId()), UnitSecrets.SECRET_ROLE),
                UnitSecrets.proxyEnvironment(unit.spec().internet().proxy(), unit.spec().enterprise(),
                        UnitSecrets.WEB_LISTENER));
    }

    /**
     * The attempt's web proxy, for checks that may open hosts. It has no placement rule: a check holds no credential,
     * and what it sends to this pod leaves for the internet anyway. It outlives the checks pod, whose deadline is
     * counted later, by a margin.
     *
     * @param deadlineSeconds what is left of the verify's one time limit
     */
    static Pod web(VerifyUnit unit, long deadlineSeconds) {
        Affinity placement = new AffinityBuilder().withNodeAffinity(NodePlacement.awayFromControlPlane()).build();
        return WebPod.of(new WebPod.Shape(unit.metadata(unit.webPod(), VerifyNames.WEB_ROLE),
                VerifyNames.webSecret(unit.runId(), unit.attemptId()), Math.max(1, deadlineSeconds) + WEB_MARGIN_SECONDS, placement),
                unit.config());
    }

    /** The same checks pod, whose commands find the attempt's web proxy by name. */
    static Pod withWeb(Pod checks, String webPodIp) {
        return new PodBuilder(checks).editSpec()
                .addToHostAliases(PodSupport.alias(webPodIp, RunUnitSpec.WEB_PROXY_ALIAS)).endSpec().build();
    }

    /** The same checks pod, which also names the pull Secrets of its service account: with a name of its own it loses them. */
    static Pod withPullSecretsOf(AttemptPull pull, Pod checks) {
        return new PodBuilder(checks).editSpec()
                .addAllToImagePullSecrets(pull.ofTheAccount()).endSpec().build();
    }

    /** It names no pull Secret, so it shows those of the service account ({@link AttemptPull}).
     *  @param deadlineSeconds what is left of the verify's one time limit */
    Pod prepare(VerifyUnit unit, long deadlineSeconds) {
        KubernetesRuntimeConfig config = unit.config();
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        return new PodBuilder()
                .withMetadata(unit.metadata(unit.preparePod(), VerifyNames.PREPARE_ROLE))
                .withSpec(hardened(deadlineSeconds)
                        .withInitContainers(PodSupport.seal(canaries, config.dnsAddress(), config))
                        .withContainers(prepareContainer(unit))
                        .withVolumes(prepareVolumes(unit))
                        .build())
                .build();
    }

    /** No claim of the build for a prepare that reads the build store: that disk may be gone, and the pod would wait for it. */
    private List<Volume> prepareVolumes(VerifyUnit unit) {
        List<Volume> volumes = new ArrayList<>();
        if (unit.spec().prepare().mounts().stream().anyMatch(mount -> VerifyUnitSpec.HANDOFF.equals(mount.volume()))) {
            volumes.add(handoff.reader(unit.runId(), VerifyUnitSpec.HANDOFF));
        }
        volumes.add(workspace(unit));
        volumes.add(PodSupport.diskEmptyDir(VerifyNames.TMP_VOLUME, sizeOf(unit)));
        return volumes;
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
        return PodSupport.withEnvironmentSecret(builder, VerifyNames.secret(unit.runId(), unit.attemptId())).build();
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
                        .withImagePullSecrets(pullSecrets(unit))
                        .withInitContainers(inits)
                        .withContainers(check(unit, last))
                        .withVolumes(workspace(unit),
                                PodSupport.memoryEmptyDir(VerifyNames.TMP_VOLUME, sizeOf(unit)))
                        .build())
                .build();
    }

    /**
     * The name of the login, for the kubelet. None without a login of its own: the API server then gives the pod the pull
     * Secrets of its service account. {@link #withPullSecretsOf} adds those beside a name.
     */
    private static List<LocalObjectReference> pullSecrets(VerifyUnit unit) {
        return unit.spec().pull() == null ? List.of()
                : List.of(new LocalObjectReference(VerifyNames.pullSecret(unit.runId(), unit.attemptId())));
    }

    /** The command as the operator typed it, in the checked-out tree, with the claim and a memory /tmp and nothing else. */
    private static Container check(VerifyUnit unit, int index) {
        ContainerSpec check = unit.spec().checks().get(index);
        return PodSupport.fromSpec(VerifyNames.check(index), check, ContainerResources.check(unit.spec(), unit.config()))
                .withWorkingDir(VerifyUnitSpec.WORKSPACE_PATH)
                .withEnv(environmentOf(check, proxyVariables(unit)))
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
        return environmentOf(check, Map.of());
    }

    /** What sends a check's downloads through the attempt's web proxy; nothing for checks that have none. */
    static Map<String, String> proxyVariables(VerifyUnit unit) {
        return unit.spec().internet().throughAProxy()
                ? CheckProxyEnvironment.of(RunUnitSpec.WEB_PROXY_ALIAS, RunUnitSpec.WEB_PROXY_PORT) : Map.of();
    }

    /** @param added the arm's own variables for this check, after the spec's guard: none can carry a credential */
    static List<EnvVar> environmentOf(ContainerSpec check, Map<String, String> added) {
        Map<String, String> environment = new LinkedHashMap<>(check.environment());
        environment.putAll(added);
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
                .withTerminationGracePeriodSeconds(UnitTeardown.STOP_GRACE.toSeconds())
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
