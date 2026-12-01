package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.SecurityContext;
import io.fabric8.kubernetes.api.model.SecurityContextBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The sign-in pod (M5 slice 5): a seal, the courier as a native sidecar, and the harness's sign-in command. The
 * command writes one file into a memory volume; the courier seals that file to the worker's one-time public key and
 * prints the ciphertext, the only channel the arm reads. Its policy allows cluster DNS and public 443, nothing else.
 */
final class SignInPod {

    static final String SEAL = PodSupport.SEAL;
    static final String COURIER = "courier";
    static final String SIGN_IN = "signin";
    static final String COURIER_COMMAND = "spire-courier";

    static final String RESULT_VOLUME = "result";

    /** The courier's only writable path: its JVM's /tmp, in memory. */
    static final String COURIER_TMP_VOLUME = "courier-tmp";

    private static final Quantity COURIER_TMP_SIZE = new Quantity("16Mi");

    /** The non-root uid and gid of the run unit images and the publisher image. */
    static final long UNIT_USER = 1001L;

    /** A slack past the seal and the start, so the worker's own wait ends before the pod's deadline. */
    private static final long MARGIN_SECONDS = 60;
    private static final long TERMINATION_GRACE_SECONDS = 30;
    private static final int HTTPS_PORT = 443;

    private SignInPod() {
    }

    /** Why this arm cannot run the spec, or empty when it can. */
    static Optional<String> refusal(SignInUnitSpec spec) {
        if (!PodSupport.isPinned(spec.image())) {
            return Optional.of("the sign-in image is not pinned: name a tag other than latest, or a digest");
        }
        if (!EnterpriseEnvironment.NONE.equals(spec.enterprise())) {
            return Optional.of("a corporate environment is not supported for a sign-in on Kubernetes");
        }
        if (resultDirectory(spec.resultPath()).isEmpty()) {
            return Optional.of("the sign-in result path must name a file inside a directory other than /");
        }
        return Optional.empty();
    }

    static Pod of(SignInUnitSpec spec, KubernetesRuntimeConfig config, String publicKey) {
        Optional<String> refused = refusal(spec);
        if (refused.isPresent()) {
            throw new IllegalArgumentException(refused.orElseThrow());
        }
        return new PodBuilder()
                .withMetadata(metadata(spec.unitId(), config))
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withSecurityContext(PodSupport.podSecurity())
                .withActiveDeadlineSeconds(deadlineSeconds(spec, config))
                .withTerminationGracePeriodSeconds(TERMINATION_GRACE_SECONDS)
                .withNewAffinity().withNodeAffinity(NodePlacement.awayFromControlPlane()).endAffinity()
                .withInitContainers(seal(config), courier(spec, config, publicKey))
                .withContainers(signIn(spec, config))
                .withVolumes(PodSupport.memoryEmptyDir(RESULT_VOLUME, new Quantity(String.valueOf(spec.diskBytes()))),
                        PodSupport.memoryEmptyDir(COURIER_TMP_VOLUME, COURIER_TMP_SIZE))
                .endSpec()
                .build();
    }

    /** The pod's deadline counts from its start: the image pull, the seal, then the person's wall clock. */
    static long deadlineSeconds(SignInUnitSpec spec, KubernetesRuntimeConfig config) {
        return spec.wallClock().toSeconds() + config.unitStartTimeout().toSeconds()
                + config.sealDeadline().toSeconds() + MARGIN_SECONDS;
    }

    /** Selects this sign-in's pod alone, owned by it so the pod's deletion removes it. No ingress rule. */
    static NetworkPolicy policy(String unitId, KubernetesRuntimeConfig config, OwnerReference pod) {
        NetworkPolicyEgressRule toPublicHttps = new NetworkPolicyEgressRuleBuilder()
                .withTo(UnitPolicies.publicAddresses(config))
                .withPorts(UnitPolicies.ports("TCP", List.of(HTTPS_PORT)))
                .build();
        return new NetworkPolicyBuilder()
                .withNewMetadata()
                .withName(SignInNames.pod(unitId))
                .withNamespace(config.namespace())
                .withLabels(SignInNames.labels(unitId))
                .withOwnerReferences(pod)
                .endMetadata()
                .withNewSpec()
                .withPodSelector(new LabelSelectorBuilder()
                        .withMatchLabels(Map.of(SignInNames.SIGN_IN_LABEL, UnitNames.digest(unitId))).build())
                .withPolicyTypes("Ingress", "Egress")
                .withEgress(UnitPolicies.toDns(config), toPublicHttps)
                .endSpec()
                .build();
    }

    /**
     * The directory the result file sits in, which the result volume is mounted at. The file must sit at the root of
     * the mount: the courier refuses a symbolic link only in the path's last component.
     */
    static Optional<String> resultDirectory(String resultPath) {
        int slash = resultPath.lastIndexOf('/');
        if (slash <= 0 || slash == resultPath.length() - 1) {
            return Optional.empty();
        }
        return Optional.of(resultPath.substring(0, slash));
    }

    private static ObjectMeta metadata(String unitId, KubernetesRuntimeConfig config) {
        return new ObjectMetaBuilder()
                .withName(SignInNames.pod(unitId))
                .withNamespace(config.namespace())
                .withLabels(SignInNames.labels(unitId))
                .withAnnotations(Map.of(SignInNames.ID_ANNOTATION, unitId))
                .build();
    }

    /** As the proxy pod's: the worker's canaries and the node's kubelet; DNS, which the policy allows, as control. */
    private static Container seal(KubernetesRuntimeConfig config) {
        List<String> canaries = new ArrayList<>(config.sealCanaries());
        canaries.addAll(NodePlacement.nodeCanaries(config));
        return PodSupport.seal(canaries, config.dnsAddress(), config);
    }

    /**
     * A native sidecar: it waits beside the sign-in command and reads the result volume, never writes it. Its root
     * filesystem is read-only; only its JVM's /tmp is writable.
     */
    private static Container courier(SignInUnitSpec spec, KubernetesRuntimeConfig config, String publicKey) {
        List<String> arguments = List.of("--file", spec.resultPath(), "--public-key", publicKey);
        return PodSupport.armOwned(COURIER, new PodSupport.ArmCommand(config.publisherImage(), COURIER_COMMAND,
                        arguments), ContainerResources.publisher())
                .withRestartPolicy("Always")
                .withSecurityContext(asUnitUser(PodSupport.restrictedReadOnly()))
                .withVolumeMounts(PodSupport.readOnlyMount(RESULT_VOLUME, resultMountPath(spec)),
                        PodSupport.writableMount(COURIER_TMP_VOLUME, PodSupport.TMP_PATH))
                .build();
    }

    /** The spec's image and command; nothing of the arm, no environment. */
    private static Container signIn(SignInUnitSpec spec, KubernetesRuntimeConfig config) {
        return new ContainerBuilder()
                .withName(SIGN_IN)
                .withImage(PodSupport.pinned(spec.image()))
                .withCommand(spec.command())
                .withResources(ContainerResources.signIn(spec, config))
                .withSecurityContext(asUnitUser(PodSupport.restrictedWritable()))
                .withVolumeMounts(PodSupport.writableMount(RESULT_VOLUME, resultMountPath(spec)))
                .build();
    }

    /**
     * The sign-in command and the courier run as one user, whatever their images say: the command may write its result
     * readable by its owner only (0600), and a group on the volume does not open such a file to anyone else.
     */
    private static SecurityContext asUnitUser(SecurityContext restricted) {
        return new SecurityContextBuilder(restricted).withRunAsUser(UNIT_USER).withRunAsGroup(UNIT_USER).build();
    }

    private static String resultMountPath(SignInUnitSpec spec) {
        return resultDirectory(spec.resultPath())
                .orElseThrow(() -> new IllegalArgumentException("the sign-in result path has no directory"));
    }
}
