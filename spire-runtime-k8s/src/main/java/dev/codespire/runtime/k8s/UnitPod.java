package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
import io.fabric8.kubernetes.api.model.Affinity;
import io.fabric8.kubernetes.api.model.AffinityBuilder;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMount;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pod U of a unit: the side that runs untrusted model output. Its network policy lets it open TCP only to its proxy
 * pod, so its agent holds placeholders and reaches the model through the proxy pod alone. Init containers run in
 * order: the seal proves the policy is in force, fetch clones, fetch-closed proves the clone path is shut, and the
 * publisher stays as a native sidecar until the pod ends.
 */
final class UnitPod {

    static final String SEAL = PodSupport.SEAL;
    static final String FETCH = "fetch";
    static final String FETCH_CLOSED = "fetch-closed";
    static final String PUBLISHER = "publisher";
    static final String AGENT = "agent";

    static final String FETCH_CLOSED_COMMAND = "spire-fetch-closed";
    static final String STAY_UNTIL_TERM = "--stay-until-term";
    static final String AGENT_TMP_VOLUME = "agent-tmp";
    /** The clone's own scratch, for a checkpoint that it reads from the build store. No other container mounts it. */
    static final String FETCH_TMP_VOLUME = "fetch-tmp";
    static final String INIT_INPUTS_SUFFIX = "-init";
    static final String HOSTNAME_TOPOLOGY = "kubernetes.io/hostname";

    private static final int INPUTS_FILE_MODE = 0444;
    private static final int FETCH_CLOSED_REFUSALS = 3;
    private static final int FETCH_CLOSED_DEADLINE_SECONDS = 30;
    private static final long TERMINATION_GRACE_SECONDS = 30;

    private UnitPod() {
    }

    /** A unit whose publisher shares this pod, so nothing of it outlives the pod. */
    static Pod of(UnitContext unit, String proxyPodIp) {
        return of(unit, proxyPodIp, null);
    }

    /**
     * @param handoff where a pushing unit's handoff lives; a read-only unit never asks it. Such a unit's publisher runs in
     *                this pod; a pushing one runs in its own pod after this one ({@link PublisherPod}).
     */
    static Pod of(UnitContext unit, String proxyPodIp, HandoffStore handoff) {
        RunUnitSpec spec = unit.spec();
        boolean pushes = UnitRefusals.writesToTheClaim(spec);
        KubernetesRuntimeConfig config = unit.config();
        long deadline = deadlineSeconds(spec, config);
        return new PodBuilder()
                .withMetadata(PodSupport.metadata(UnitNames.unitPod(spec.runId()), UnitPolicies.UNIT_ROLE, unit))
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withShareProcessNamespace(false)
                .withSecurityContext(pushes ? PodSupport.podSecurityWithDisk() : PodSupport.podSecurity())
                .withActiveDeadlineSeconds(deadline)
                .withTerminationGracePeriodSeconds(TERMINATION_GRACE_SECONDS)
                .withAffinity(onTheProxyPodsNode(spec.runId()))
                .withHostAliases(PodSupport.alias(proxyPodIp, RunUnitSpec.MODEL_PROXY_ALIAS,
                        RunUnitSpec.FETCH_PROXY_ALIAS))
                .withInitContainers(pushes ? pushingInits(spec, config) : readOnlyInits(spec, config))
                .withContainers(agent(spec, config))
                .withVolumes(volumes(spec, pushes ? handoff : null))
                .endSpec()
                .build();
    }

    /** The same pod, whose agent finds its web proxy by name. */
    static Pod withWebProxy(Pod pod, String webPodIp) {
        return new PodBuilder(pod).editSpec()
                .addToHostAliases(PodSupport.alias(webPodIp, RunUnitSpec.WEB_PROXY_ALIAS)).endSpec().build();
    }

    /**
     * The agent speaks plain HTTP to the model proxy (the prompts quote the reviewed source and diff) and to the fetch
     * proxy, so the unit pod is required on its own proxy pod's node: that traffic never crosses the cluster network.
     * An affinity, not a nodeName, so the scheduler still checks the node's resources; a node with no room leaves the
     * pod Unschedulable, and {@link PairStart} then makes the unit's pods again on another node. The control-plane
     * preference is the proxy pod's too; the required term decides, so it only agrees with the proxy pod's choice.
     */
    static Affinity onTheProxyPodsNode(String runId) {
        return new AffinityBuilder()
                .withNewPodAffinity()
                .addNewRequiredDuringSchedulingIgnoredDuringExecution()
                .withNewLabelSelector().withMatchLabels(UnitNames.labels(runId, UnitPolicies.PROXY_ROLE)).endLabelSelector()
                .withTopologyKey(HOSTNAME_TOPOLOGY)
                .endRequiredDuringSchedulingIgnoredDuringExecution()
                .endPodAffinity()
                .withNodeAffinity(NodePlacement.awayFromControlPlane())
                .build();
    }

    /**
     * The pod's deadline counts from its start, so it covers what comes before the agent as well as the agent's wall
     * clock: the image pulls (as long as create waits for a start), the seal and the fetch (the init timeout). A slow
     * pull then never takes time from the agent.
     */
    static long deadlineSeconds(RunUnitSpec spec, KubernetesRuntimeConfig config) {
        return spec.wallClock().toSeconds() + config.initTimeout().toSeconds()
                + config.unitStartTimeout().toSeconds() + config.sealDeadline().toSeconds();
    }

    /** No publisher: it holds the write credential, and runs in a pod of its own ({@link PublisherPod}). */
    private static List<Container> pushingInits(RunUnitSpec spec, KubernetesRuntimeConfig config) {
        return List.of(seal(config), fetch(spec), fetchClosed(config));
    }

    private static List<Container> readOnlyInits(RunUnitSpec spec, KubernetesRuntimeConfig config) {
        return List.of(seal(config), fetch(spec), fetchClosed(config), publisher(spec));
    }

    private static Container seal(KubernetesRuntimeConfig config) {
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        // Required by the config (M5-FR-47), so it is always here.
        canaries.add(config.apiCanary());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        String control = RunUnitSpec.MODEL_PROXY_ALIAS + ":" + RunUnitSpec.MODEL_PROXY_PORT;
        return PodSupport.seal(canaries, control, config);
    }

    private static Container fetch(RunUnitSpec spec) {
        ContainerBuilder builder = PodSupport.fromSpec(FETCH, spec.init(), ContainerResources.fetch())
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(initMountsOf(spec));
        return PodSupport.withEnvironmentSecret(builder, UnitNames.environmentSecret(spec.runId(), "fetch")).build();
    }

    private static Container fetchClosed(KubernetesRuntimeConfig config) {
        String proxy = RunUnitSpec.FETCH_PROXY_ALIAS;
        List<String> arguments = List.of(
                "--close", proxy + ":" + RunUnitSpec.FETCH_CLOSE_PORT,
                "--target", proxy + ":" + RunUnitSpec.FETCH_PROXY_PORT,
                "--refusals", String.valueOf(FETCH_CLOSED_REFUSALS),
                "--deadline-s", String.valueOf(FETCH_CLOSED_DEADLINE_SECONDS));
        return PodSupport.armOwned(FETCH_CLOSED, new PodSupport.ArmCommand(config.publisherImage(),
                FETCH_CLOSED_COMMAND, arguments), ContainerResources.seal()).build();
    }

    /** A native sidecar: an init container that restarts always and so runs beside the agent until the pod ends. */
    private static Container publisher(RunUnitSpec spec) {
        ContainerSpec publisher = spec.publisher();
        List<String> arguments = new ArrayList<>(publisher.argv());
        arguments.add(STAY_UNTIL_TERM);
        ContainerBuilder builder = PodSupport.fromSpec(PUBLISHER, publisher, ContainerResources.publisher())
                .withArgs(arguments)
                .withRestartPolicy("Always")
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(mountsOf(publisher));
        return PodSupport.withEnvironmentSecret(builder,
                UnitNames.environmentSecret(spec.runId(), "publisher")).build();
    }

    private static Container agent(RunUnitSpec spec, KubernetesRuntimeConfig config) {
        List<VolumeMount> mounts = new ArrayList<>(mountsOf(spec.agent()));
        mounts.add(PodSupport.writableMount(AGENT_TMP_VOLUME, PodSupport.TMP_PATH));
        ContainerBuilder builder = PodSupport.fromSpec(AGENT, spec.agent(), ContainerResources.agent(spec, config))
                .withSecurityContext(PodSupport.restrictedWritable())
                .withVolumeMounts(mounts);
        return PodSupport.withEnvironmentSecret(builder, UnitNames.environmentSecret(spec.runId(), "agent")).build();
    }

    /**
     * Init's inputs mount is an empty directory: the clone never reads inputs, and the arm delivers the files as a
     * Secret the agent alone mounts.
     */
    private static List<VolumeMount> initMountsOf(RunUnitSpec spec) {
        List<VolumeMount> mounts = new ArrayList<>();
        for (Mount mount : spec.init().mounts()) {
            mounts.add(volumeMount(initVolumeOf(spec, mount), mount));
        }
        if (StoreLink.isIn(spec.init())) {
            mounts.add(PodSupport.writableMount(FETCH_TMP_VOLUME, PodSupport.TMP_PATH));
        }
        return mounts;
    }

    /** Another run's handoff has a volume name of its own: by the mount's name it would be this unit's new claim. */
    private static String initVolumeOf(RunUnitSpec spec, Mount mount) {
        if (mount.run() != null) {
            return CheckpointClaim.VOLUME;
        }
        return isInputs(spec, mount.volume()) ? mount.volume() + INIT_INPUTS_SUFFIX : mount.volume();
    }

    private static List<VolumeMount> mountsOf(ContainerSpec container) {
        List<VolumeMount> mounts = new ArrayList<>();
        for (Mount mount : container.mounts()) {
            mounts.add(volumeMount(mount.volume(), mount));
        }
        return mounts;
    }

    private static VolumeMount volumeMount(String volume, Mount mount) {
        return mount.readOnly()
                ? PodSupport.readOnlyMount(volume, mount.path())
                : PodSupport.writableMount(volume, mount.path());
    }

    private static boolean isInputs(RunUnitSpec spec, String volume) {
        return spec.inputs() != null && spec.inputs().volume().equals(volume);
    }

    /** {@code handoff} is null for a unit whose publisher shares this pod: every volume then ends with the pod. */
    private static List<Volume> volumes(RunUnitSpec spec, HandoffStore handoff) {
        Quantity size = new Quantity(String.valueOf(spec.diskBytes()));
        List<Volume> volumes = new ArrayList<>();
        for (String name : sharedVolumeNames(spec)) {
            boolean outlivesThePod = handoff != null && isMountedBy(spec.publisher(), name);
            volumes.add(outlivesThePod ? handoff.writer(spec.runId(), name) : PodSupport.diskEmptyDir(name, size));
        }
        if (spec.inputs() != null) {
            volumes.add(PodSupport.diskEmptyDir(spec.inputs().volume() + INIT_INPUTS_SUFFIX, size));
            volumes.add(inputsSecretVolume(spec));
        }
        volumes.add(PodSupport.memoryEmptyDir(AGENT_TMP_VOLUME, size));
        if (StoreLink.isIn(spec.init())) {
            volumes.add(PodSupport.diskEmptyDir(FETCH_TMP_VOLUME,
                    new Quantity(String.valueOf(PublisherPod.STORE_SCRATCH_BYTES))));
        }
        CheckpointClaim.of(spec).ifPresent(start -> volumes.add(handoff.reader(start.run(), CheckpointClaim.VOLUME)));
        return volumes;
    }

    private static boolean isMountedBy(ContainerSpec container, String volume) {
        return container.mounts().stream().anyMatch(mount -> mount.volume().equals(volume));
    }

    private static Set<String> sharedVolumeNames(RunUnitSpec spec) {
        Set<String> names = new LinkedHashSet<>();
        for (ContainerSpec container : List.of(spec.init(), spec.agent(), spec.publisher())) {
            for (Mount mount : container.mounts()) {
                if (!isInputs(spec, mount.volume())) {
                    names.add(mount.volume());
                }
            }
        }
        return names;
    }

    private static Volume inputsSecretVolume(RunUnitSpec spec) {
        return new VolumeBuilder()
                .withName(spec.inputs().volume())
                .withNewSecret()
                .withSecretName(UnitNames.inputsSecret(spec.runId()))
                .withDefaultMode(INPUTS_FILE_MODE)
                .endSecret()
                .build();
    }
}
