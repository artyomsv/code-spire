package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.PodFixtures.CONFIG;
import static dev.codespire.runtime.k8s.PodFixtures.container;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.networking.v1.IPBlock;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The sign-in pod and its policy, and the rules {@link PodManifestRulesTest} holds for a unit's pods. */
class SignInPodTest {

    static final String UNIT_ID = "TEST-signin:github/TEST-owner:1";
    private static final String RESULT_PATH = "/TEST/home/auth.json";
    private static final String PUBLIC_KEY = "TEST-key";
    private static final long MEMORY_BYTES = 512L * 1024 * 1024;
    private static final long DISK_BYTES = 1024L * 1024;

    private static final OwnerReference OWNER = new OwnerReferenceBuilder().withApiVersion("v1").withKind("Pod")
            .withName(SignInNames.pod(UNIT_ID)).withUid("TEST-uid").build();

    static SignInUnitSpec spec(String image, EnterpriseEnvironment enterprise, String resultPath) {
        return new SignInUnitSpec(UNIT_ID, image, List.of("test-login", "--TEST-flag"), resultPath, enterprise,
                MEMORY_BYTES, 1_000_000_000L, DISK_BYTES, Duration.ofMinutes(15), Duration.ofMinutes(4));
    }

    static SignInUnitSpec spec() {
        return spec("TEST-agent:TEST", EnterpriseEnvironment.NONE, RESULT_PATH);
    }

    static Pod pod() {
        return SignInPod.of(spec(), CONFIG, PUBLIC_KEY);
    }

    private final Pod pod = pod();

    @Test
    void initContainersAreSealThenCourier() {
        assertEquals(List.of("seal", "courier"), names(pod.getSpec().getInitContainers()));
        assertEquals(List.of("signin"), names(pod.getSpec().getContainers()));
    }

    @Test
    void theCourierIsANativeSidecarOnThePublisherImage() {
        Container courier = container(pod, "courier");

        assertEquals("Always", courier.getRestartPolicy());
        assertEquals("TEST-publisher:TEST", courier.getImage());
        assertEquals(List.of("spire-courier"), courier.getCommand());
        assertEquals(List.of("--file", "/TEST/home/auth.json", "--public-key", "TEST-key"), courier.getArgs());
        assertNull(container(pod, "seal").getRestartPolicy());
    }

    @Test
    void theSealHasTheWorkerAndNodeCanariesAndDnsAsControl() {
        Container seal = container(pod, "seal");

        assertEquals(List.of("spire-seal"), seal.getCommand());
        assertEquals(List.of("--canary", "192.0.2.10:9999", "--canary", "$(SPIRE_NODE_IP):10250",
                "--control", "192.0.2.53:53", "--rounds", "5", "--timeout-ms", "500", "--interval-ms", "250",
                "--deadline-s", "60"), seal.getArgs());
        assertTrue(!seal.getArgs().contains(CONFIG.apiCanary()), "the policy allows no API server address");
        Container withoutNode = container(SignInPod.of(spec(), PodFixtures.nodeCanaryOff(), PUBLIC_KEY), "seal");
        assertEquals(List.of("--canary", "192.0.2.10:9999", "--control", "192.0.2.53:53", "--rounds", "5",
                "--timeout-ms", "500", "--interval-ms", "250", "--deadline-s", "60"), withoutNode.getArgs());
    }

    @Test
    void theSignInContainerRunsTheSpecsCommandAndNothingOfTheArm() {
        Container signIn = container(pod, "signin");

        assertEquals("TEST-agent:TEST", signIn.getImage());
        assertEquals(List.of("test-login", "--TEST-flag"), signIn.getCommand());
        assertTrue(signIn.getArgs() == null || signIn.getArgs().isEmpty(), String.valueOf(signIn.getArgs()));
        assertTrue(signIn.getEnvFrom() == null || signIn.getEnvFrom().isEmpty());
        assertTrue(signIn.getPorts() == null || signIn.getPorts().isEmpty());
        assertEquals(new Quantity("1000m"), signIn.getResources().getLimits().get("cpu"));
        assertEquals(new Quantity(String.valueOf(MEMORY_BYTES)), signIn.getResources().getLimits().get("memory"));
    }

    @Test
    void theResultVolumeIsMemoryBackedAndReadOnlyForTheCourier() {
        assertEquals(List.of("result", "courier-tmp"),
                pod.getSpec().getVolumes().stream().map(Volume::getName).toList());
        Volume result = pod.getSpec().getVolumes().get(0);
        assertEquals("Memory", result.getEmptyDir().getMedium());
        assertEquals(new Quantity(String.valueOf(DISK_BYTES)), result.getEmptyDir().getSizeLimit());

        List<VolumeMount> courierMounts = container(pod, "courier").getVolumeMounts();
        assertEquals(2, courierMounts.size());
        VolumeMount courier = courierMounts.get(0);
        assertEquals("result", courier.getName());
        assertEquals("/TEST/home", courier.getMountPath());
        assertEquals(true, courier.getReadOnly());
        VolumeMount signIn = onlyMount(container(pod, "signin"));
        assertEquals("result", signIn.getName());
        assertEquals("/TEST/home", signIn.getMountPath());
        assertEquals(false, signIn.getReadOnly());
        assertTrue(container(pod, "seal").getVolumeMounts() == null
                || container(pod, "seal").getVolumeMounts().isEmpty());
    }

    @Test
    void noEnvironmentEntryCarriesAValue() {
        for (Container container : PodFixtures.allContainers(pod)) {
            List<EnvVar> expected = container.getName().equals("seal") ? List.of(NodePlacement.nodeIp()) : List.of();
            List<EnvVar> env = container.getEnv() == null ? List.of() : container.getEnv();
            assertEquals(expected, env, container.getName());
            for (EnvVar entry : env) {
                assertNull(entry.getValue(), container.getName() + " " + entry.getName());
            }
            assertTrue(container.getEnvFrom() == null || container.getEnvFrom().isEmpty(), container.getName());
        }
    }

    @Test
    void thePodIsRestrictedHoldsNoTokenAndEveryContainerHasRequestsAndLimits() {
        assertEquals("Never", pod.getSpec().getRestartPolicy());
        assertEquals(false, pod.getSpec().getAutomountServiceAccountToken());
        assertEquals(false, pod.getSpec().getEnableServiceLinks());
        assertNotEquals(Boolean.TRUE, pod.getSpec().getShareProcessNamespace());
        assertEquals(true, pod.getSpec().getSecurityContext().getRunAsNonRoot());
        assertEquals("RuntimeDefault", pod.getSpec().getSecurityContext().getSeccompProfile().getType());
        assertEquals(NodePlacement.awayFromControlPlane(), pod.getSpec().getAffinity().getNodeAffinity());
        assertEquals("test-ns", pod.getMetadata().getNamespace());
        assertEquals(SignInNames.pod(UNIT_ID), pod.getMetadata().getName());
        for (Container container : PodFixtures.allContainers(pod)) {
            assertEquals(false, container.getSecurityContext().getAllowPrivilegeEscalation(), container.getName());
            assertEquals(List.of("ALL"), container.getSecurityContext().getCapabilities().getDrop(),
                    container.getName());
            assertTrue(container.getImage().endsWith(":TEST"), container.getImage());
            for (String resource : List.of("cpu", "memory")) {
                assertTrue(container.getResources().getRequests().containsKey(resource),
                        container.getName() + " request " + resource);
                assertTrue(container.getResources().getLimits().containsKey(resource),
                        container.getName() + " limit " + resource);
            }
        }
    }

    /** Task 2 minor 3: the courier only reads, so nothing but its JVM's memory /tmp is writable. */
    @Test
    void theCourierRunsOnAReadOnlyRootWithAMemoryTmp() {
        Container courier = container(pod, "courier");

        assertEquals(true, courier.getSecurityContext().getReadOnlyRootFilesystem());
        VolumeMount tmp = courier.getVolumeMounts().get(1);
        assertEquals("courier-tmp", tmp.getName());
        assertEquals("/tmp", tmp.getMountPath());
        Volume volume = pod.getSpec().getVolumes().get(1);
        assertEquals("Memory", volume.getEmptyDir().getMedium());
        assertEquals(new Quantity("16Mi"), volume.getEmptyDir().getSizeLimit());
    }

    /** The command may write its result 0600; the courier can read it only as the same uid. */
    @Test
    void theSignInCommandAndTheCourierRunAsOneUser() {
        for (String name : List.of("signin", "courier")) {
            assertEquals(1001L, container(pod, name).getSecurityContext().getRunAsUser(), name);
            assertEquals(1001L, container(pod, name).getSecurityContext().getRunAsGroup(), name);
            assertEquals(false, container(pod, name).getSecurityContext().getAllowPrivilegeEscalation(), name);
        }
    }

    @Test
    void thePodStopsByItself() {
        // 15 min wall clock, 60 s start timeout, 60 s seal deadline, 60 s slack.
        assertEquals(900L + 60 + 60 + 60, pod.getSpec().getActiveDeadlineSeconds());
        assertEquals(30L, pod.getSpec().getTerminationGracePeriodSeconds());
    }

    @Test
    void thePolicyAllowsDnsAndPublicFourFourThreeOnly() {
        KubernetesRuntimeConfig config = new KubernetesRuntimeConfig("test-ns", "TEST-publisher:TEST",
                "TEST-egress:TEST", List.of("192.0.2.10:9999"), "192.0.2.20:443", "192.0.2.53:53", "kube-system",
                Map.of("k8s-app", "kube-dns"), List.of("10.9.0.0/16"), List.of("203.0.113.0/24"), 5,
                Duration.ofMillis(500), Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(90),
                "250m", "1Gi", KubernetesRuntimeConfig.NodeCanary.KUBELET);
        NetworkPolicy policy = SignInPod.policy(UNIT_ID, config, OWNER);

        assertEquals(List.of("Ingress", "Egress"), policy.getSpec().getPolicyTypes());
        assertTrue(policy.getSpec().getIngress() == null || policy.getSpec().getIngress().isEmpty());
        List<NetworkPolicyEgressRule> egress = policy.getSpec().getEgress();
        assertEquals(2, egress.size());
        assertEquals(UnitPolicies.toDns(config), egress.get(0));
        NetworkPolicyEgressRule web = egress.get(1);
        assertEquals(1, web.getPorts().size());
        assertEquals("TCP", web.getPorts().get(0).getProtocol());
        assertEquals(443, web.getPorts().get(0).getPort().getIntVal());
        assertEquals(1, web.getTo().size());
        IPBlock block = web.getTo().get(0).getIpBlock();
        assertEquals("0.0.0.0/0", block.getCidr());
        List<String> except = new ArrayList<>(UnitPolicies.PRIVATE_RANGES);
        except.add("203.0.113.0/24");
        assertEquals(except, block.getExcept());
    }

    @Test
    void thePolicySelectsThisSignInOnlyAndIsOwnedByItsPod() {
        NetworkPolicy policy = SignInPod.policy(UNIT_ID, CONFIG, OWNER);

        assertEquals(SignInNames.pod(UNIT_ID), policy.getMetadata().getName());
        assertEquals("test-ns", policy.getMetadata().getNamespace());
        assertEquals(List.of(OWNER), policy.getMetadata().getOwnerReferences());
        assertEquals(Map.of(SignInNames.SIGN_IN_LABEL, UnitNames.digest(UNIT_ID)),
                policy.getSpec().getPodSelector().getMatchLabels());
        assertEquals(pod.getMetadata().getLabels().get(SignInNames.SIGN_IN_LABEL),
                policy.getSpec().getPodSelector().getMatchLabels().get(SignInNames.SIGN_IN_LABEL));
        assertNotEquals(policy.getSpec().getPodSelector(),
                SignInPod.policy(UNIT_ID + "-other", CONFIG, OWNER).getSpec().getPodSelector());
    }

    @Test
    void anUnpinnedImageIsRefused() {
        for (String image : List.of("TEST-agent:latest", "registry.test:5000/TEST-agent")) {
            SignInUnitSpec unpinned = spec(image, EnterpriseEnvironment.NONE, RESULT_PATH);
            assertTrue(SignInPod.refusal(unpinned).isPresent(), image);
            assertThrows(IllegalArgumentException.class, () -> SignInPod.of(unpinned, CONFIG, PUBLIC_KEY));
        }
        assertTrue(SignInPod.refusal(spec()).isEmpty());
    }

    @Test
    void anEnterpriseEnvironmentIsRefused() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", "TEST-proxy"));
        SignInUnitSpec withProxy = spec("TEST-agent:TEST", corporate, RESULT_PATH);

        assertTrue(SignInPod.refusal(withProxy).isPresent());
        assertThrows(IllegalArgumentException.class, () -> SignInPod.of(withProxy, CONFIG, PUBLIC_KEY));
    }

    @Test
    void aResultPathWithNoDirectoryIsRefused() {
        for (String path : List.of("/auth.json", "/TEST/home/")) {
            SignInUnitSpec bare = spec("TEST-agent:TEST", EnterpriseEnvironment.NONE, path);
            assertTrue(SignInPod.refusal(bare).isPresent(), path);
            assertThrows(IllegalArgumentException.class, () -> SignInPod.of(bare, CONFIG, PUBLIC_KEY));
        }
    }

    private static List<String> names(List<Container> containers) {
        return containers.stream().map(Container::getName).toList();
    }

    private static VolumeMount onlyMount(Container container) {
        assertEquals(1, container.getVolumeMounts().size(), container.getName());
        return container.getVolumeMounts().get(0);
    }
}
