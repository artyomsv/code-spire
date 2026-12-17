package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.ContainerPortBuilder;
import io.fabric8.kubernetes.api.model.HostAlias;
import io.fabric8.kubernetes.api.model.HostAliasBuilder;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.PodSecurityContext;
import io.fabric8.kubernetes.api.model.PodSecurityContextBuilder;
import io.fabric8.kubernetes.api.model.Probe;
import io.fabric8.kubernetes.api.model.ProbeBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ResourceRequirements;
import io.fabric8.kubernetes.api.model.SeccompProfileBuilder;
import io.fabric8.kubernetes.api.model.SecurityContext;
import io.fabric8.kubernetes.api.model.SecurityContextBuilder;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What the proxy pod and the unit pod share: restricted hardening, metadata, probes, volumes and the seal. */
final class PodSupport {

    /** The seal container's name in every pod the arm creates. */
    static final String SEAL = "seal";

    static final String SEAL_COMMAND = "spire-seal";
    static final String TMP_PATH = "/tmp";
    static final String RESTRICTED_SECCOMP = "RuntimeDefault";
    static final int SEAL_INTERVAL_MILLIS = 250;
    static final String MEMORY_MEDIUM = "Memory";

    private PodSupport() {
    }

    /** An arm-owned container's image, command and arguments. */
    record ArmCommand(String image, String command, List<String> arguments) {
    }

    static ObjectMeta metadata(String name, String role, UnitContext unit) {
        return new ObjectMetaBuilder()
                .withName(name)
                .withNamespace(unit.namespace())
                .withLabels(UnitNames.labels(unit.runId(), role))
                .withAnnotations(Map.of(UnitNames.RUN_ID_ANNOTATION, unit.runId()))
                .withOwnerReferences(unit.anchor())
                .build();
    }

    /** An image with no tag runs whatever is newest; a unit runs one exact build, by tag or by digest. */
    static String pinned(String image) {
        if (!isPinned(image)) {
            throw new IllegalArgumentException("image " + image
                    + " is not pinned: name a tag other than latest, or a digest");
        }
        return image;
    }

    /** A digest, or a tag that is neither empty nor latest. */
    static boolean isPinned(String image) {
        if (image == null || image.isBlank()) {
            return false;
        }
        if (image.contains("@sha256:")) {
            return true;
        }
        String lastSegment = image.substring(image.lastIndexOf('/') + 1);
        int colon = lastSegment.lastIndexOf(':');
        if (colon < 0) {
            return false;
        }
        String tag = lastSegment.substring(colon + 1);
        return !tag.isEmpty() && !"latest".equals(tag);
    }

    static PodSecurityContext podSecurity() {
        return new PodSecurityContextBuilder()
                .withRunAsNonRoot(true)
                .withSeccompProfile(new SeccompProfileBuilder().withType(RESTRICTED_SECCOMP).build())
                .build();
    }

    /**
     * {@link #podSecurity()} for a pod that mounts a run's disk: a new disk belongs to root, and the agent and the
     * publisher run as one user of the unit images.
     */
    static PodSecurityContext podSecurityWithDisk() {
        return new PodSecurityContextBuilder(podSecurity())
                .withFsGroup(SignInPod.UNIT_USER)
                .withFsGroupChangePolicy("OnRootMismatch")
                .build();
    }

    /** {@link #restrictedWritable()} on a read-only root filesystem. */
    static SecurityContext restrictedReadOnly() {
        return restrictedBase().withReadOnlyRootFilesystem(true).build();
    }

    /** No privilege escalation, every capability dropped, the runtime's default seccomp profile. */
    static SecurityContext restrictedWritable() {
        return restrictedBase().withReadOnlyRootFilesystem(false).build();
    }

    private static SecurityContextBuilder restrictedBase() {
        return new SecurityContextBuilder()
                .withAllowPrivilegeEscalation(false)
                .withNewCapabilities().withDrop("ALL").endCapabilities()
                .withSeccompProfile(new SeccompProfileBuilder().withType(RESTRICTED_SECCOMP).build());
    }

    static List<String> sealArguments(List<String> canaries, String control, KubernetesRuntimeConfig config) {
        List<String> arguments = new ArrayList<>();
        for (String canary : canaries) {
            arguments.add("--canary");
            arguments.add(canary);
        }
        arguments.add("--control");
        arguments.add(control);
        arguments.add("--rounds");
        arguments.add(String.valueOf(config.sealRounds()));
        arguments.add("--timeout-ms");
        arguments.add(String.valueOf(config.sealTimeout().toMillis()));
        arguments.add("--interval-ms");
        arguments.add(String.valueOf(SEAL_INTERVAL_MILLIS));
        arguments.add("--deadline-s");
        arguments.add(String.valueOf(config.sealDeadline().toSeconds()));
        return List.copyOf(arguments);
    }

    /**
     * A pod's seal: {@code spire-seal} from the publisher image. With the node canary on, it carries the node's IP as
     * its one environment entry, which the caller's canary list names as {@link NodePlacement#nodeCanaryArgument()}.
     */
    static Container seal(List<String> canaries, String control, KubernetesRuntimeConfig config) {
        ContainerBuilder builder = armOwned(SEAL, new ArmCommand(config.publisherImage(), SEAL_COMMAND,
                sealArguments(canaries, control, config)), ContainerResources.seal());
        if (config.nodeCanary() == KubernetesRuntimeConfig.NodeCanary.KUBELET) {
            builder.withEnv(NodePlacement.nodeIp());
        }
        return builder.build();
    }

    /** An arm-owned container: the arm's own image and command, no environment, no mounts. */
    static ContainerBuilder armOwned(String name, ArmCommand command, ResourceRequirements resources) {
        return new ContainerBuilder()
                .withName(name)
                .withImage(pinned(command.image()))
                .withCommand(command.command())
                .withArgs(command.arguments())
                .withResources(resources)
                .withSecurityContext(restrictedWritable());
    }

    /** A container from the spec: its argv is the args, its entrypoint (if any) the command. */
    static ContainerBuilder fromSpec(String name, ContainerSpec spec, ResourceRequirements resources) {
        ContainerBuilder builder = new ContainerBuilder()
                .withName(name)
                .withImage(pinned(spec.image()))
                .withArgs(spec.argv())
                .withResources(resources);
        if (spec.entrypoint() != null) {
            builder.withCommand(spec.entrypoint());
        }
        return builder;
    }

    static ContainerBuilder withEnvironmentSecret(ContainerBuilder builder, String secretName) {
        return builder.addNewEnvFrom().withNewSecretRef().withName(secretName).withOptional(false)
                .endSecretRef().endEnvFrom();
    }

    static Probe tcpStartup(int port, int periodSeconds, int failureThreshold) {
        return new ProbeBuilder()
                .withNewTcpSocket().withPort(new IntOrString(port)).endTcpSocket()
                .withPeriodSeconds(periodSeconds)
                .withFailureThreshold(failureThreshold)
                .build();
    }

    static ContainerBuilder listening(ContainerBuilder builder, int port) {
        return builder.withPorts(new ContainerPortBuilder().withContainerPort(port).withProtocol("TCP").build());
    }

    static VolumeMount readOnlyMount(String volume, String path) {
        return new VolumeMountBuilder().withName(volume).withMountPath(path).withReadOnly(true).build();
    }

    static VolumeMount writableMount(String volume, String path) {
        return new VolumeMountBuilder().withName(volume).withMountPath(path).withReadOnly(false).build();
    }

    /** An emptyDir in the node's memory: its size counts against the pod's memory. */
    static Volume memoryEmptyDir(String name, Quantity sizeLimit) {
        return new VolumeBuilder().withName(name)
                .withNewEmptyDir().withMedium(MEMORY_MEDIUM).withSizeLimit(sizeLimit).endEmptyDir().build();
    }

    /** An emptyDir on the node's disk: past its size limit the kubelet evicts the pod. */
    static Volume diskEmptyDir(String name, Quantity sizeLimit) {
        return new VolumeBuilder().withName(name).withNewEmptyDir().withSizeLimit(sizeLimit).endEmptyDir().build();
    }

    static HostAlias alias(String address, String... names) {
        return new HostAliasBuilder().withIp(address).withHostnames(names).build();
    }
}
