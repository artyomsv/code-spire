package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.VerifyMocks.RUN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.networking.v1.IPBlock;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The pod, the policies, the Secret and the variables that let a verify's checks open the hosts an administrator named. */
class VerifyWebShapeTest {

    private static final String REGISTRY = "10.20.30.40/32";
    private static final CheckInternet LISTED = CheckInternet.through(
            new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test")));
    private static final CheckInternet OPEN = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));

    private static VerifyUnit unit(CheckInternet internet) {
        VerifyUnitSpec spec = VerifyMocks.spec("TEST-one", "TEST-two").withInternet(internet);
        return new VerifyUnit(spec, PodFixtures.CONFIG.withAgentAllowedCidrs(List.of(REGISTRY)), PodFixtures.ANCHOR);
    }

    private static Map<String, String> labels(String role) {
        return VerifyNames.labels(unit(LISTED), role);
    }

    private static List<String> blocksOf(NetworkPolicy policy) {
        return policy.getSpec().getEgress().stream().flatMap(rule -> rule.getTo().stream())
                .map(peer -> peer.getIpBlock()).filter(Objects::nonNull).map(IPBlock::getCidr).toList();
    }

    private static Map<String, String> environmentOf(Pod checks, String container) {
        Map<String, String> environment = new LinkedHashMap<>();
        List<Container> all = new ArrayList<>(checks.getSpec().getInitContainers());
        all.addAll(checks.getSpec().getContainers());
        for (EnvVar variable : all.stream().filter(c -> c.getName().equals(container)).findFirst().orElseThrow().getEnv()) {
            environment.put(variable.getName(), variable.getValue());
        }
        return environment;
    }

    @Test
    void theWebPodHasTheAttemptsLabelItsOwnRoleAndNoPlacementBesideItsChecks() {
        Pod pod = VerifyPods.web(unit(LISTED), 100);

        assertEquals(VerifyMocks.webPod(), pod.getMetadata().getName());
        assertEquals(labels(VerifyNames.WEB_ROLE), pod.getMetadata().getLabels());
        assertEquals(List.of(PodFixtures.ANCHOR), pod.getMetadata().getOwnerReferences());
        assertNull(pod.getSpec().getAffinity().getPodAffinity(), "a claim on another node would keep the checks from starting");
        assertEquals(List.of(PodSupport.SEAL), pod.getSpec().getInitContainers().stream().map(Container::getName).toList());
        assertFalse(pod.getSpec().getAutomountServiceAccountToken());
    }

    /** The checks pod's deadline is counted later, so the proxy must not end first. */
    @Test
    void theWebPodOutlivesTheChecksPod() {
        assertEquals(160, VerifyPods.web(unit(LISTED), 100).getSpec().getActiveDeadlineSeconds());
    }

    @Test
    void theWebPodHoldsItsConfigurationAndNoCredential() {
        Container proxy = PodFixtures.container(VerifyPods.web(unit(LISTED), 100), WebPod.WEB_PROXY);
        Secret secret = VerifyPods.webSecret(unit(LISTED));

        assertEquals(VerifyNames.webSecret(RUN, VerifyMocks.ATTEMPT), proxy.getEnvFrom().getFirst().getSecretRef().getName());
        assertEquals(1, proxy.getEnvFrom().size());
        assertEquals(VerifyNames.webSecret(RUN, VerifyMocks.ATTEMPT), secret.getMetadata().getName());
        assertFalse(secret.getData().containsKey("SPIRE_CLONE_SECRET"), "the forge credential is in the web proxy's Secret");
        assertEquals(2, secret.getData().size());
        assertTrue(VerifySecrets.of(RUN, VerifyNames.attempt(VerifyMocks.ATTEMPT)).contains(secret.getMetadata().getName()),
                "a cancel, a park and a release must know this Secret's name: the arm may not list one");
    }

    @Test
    void onlyTheChecksPodOfTheSameAttemptMayOpenTheWebProxysOnePort() {
        NetworkPolicy web = VerifyPolicies.web(unit(LISTED));

        assertEquals(labels(VerifyNames.WEB_ROLE), web.getSpec().getPodSelector().getMatchLabels());
        assertEquals(1, web.getSpec().getIngress().size());
        NetworkPolicyIngressRule ingress = web.getSpec().getIngress().getFirst();
        assertEquals(labels(VerifyNames.CHECKS_ROLE), ingress.getFrom().getFirst().getPodSelector().getMatchLabels());
        assertEquals(1, ingress.getFrom().size());
        assertEquals(List.of(8891), ingress.getPorts().stream().map(port -> port.getPort().getIntVal()).toList());
        assertEquals(labels(VerifyNames.WEB_ROLE), web.getMetadata().getLabels(), "the attempt's removal finds it by label");
    }

    /** As for an agent's web proxy: a list reaches the blocks opened for agents, open reaches no private block. */
    @Test
    void aListReachesTheAgentsPrivateBlocksAndOpenReachesNone() {
        assertEquals(List.of("0.0.0.0/0", REGISTRY), blocksOf(VerifyPolicies.web(unit(LISTED))));
        assertEquals(List.of("0.0.0.0/0"), blocksOf(VerifyPolicies.web(unit(OPEN))));
    }

    @Test
    void theChecksPolicyOpensDnsAndTheWebProxyOfItsAttemptAndNothingElse() {
        List<NetworkPolicyEgressRule> egress = VerifyPolicies.checks(unit(LISTED)).getSpec().getEgress();

        assertEquals(2, egress.size());
        assertEquals(UnitPolicies.toDns(PodFixtures.CONFIG), egress.getFirst());
        assertEquals(labels(VerifyNames.WEB_ROLE), egress.getLast().getTo().getFirst().getPodSelector().getMatchLabels());
        assertEquals(1, egress.getLast().getTo().size());
        assertEquals(List.of(8891), egress.getLast().getPorts().stream().map(port -> port.getPort().getIntVal()).toList());
        assertEquals(List.of(), blocksOf(VerifyPolicies.checks(unit(LISTED))), "a check may open an address itself");
    }

    @Test
    void checksWithNoWebProxyKeepDnsAlone() {
        for (CheckInternet none : List.of(CheckInternet.AS_INSTALLED, CheckInternet.CLOSED)) {
            assertEquals(List.of(UnitPolicies.toDns(PodFixtures.CONFIG)),
                    VerifyPolicies.checks(unit(none)).getSpec().getEgress(), none.kind().name());
        }
    }

    @Test
    void everyCheckBehindTheWebProxyGetsItsVariablesAndAJvmItsOptions() {
        Pod checks = new VerifyPods(null).checks(unit(LISTED), 60);

        for (String container : List.of(VerifyNames.check(0), VerifyNames.check(1))) {
            Map<String, String> environment = environmentOf(checks, container);
            assertEquals("http://spire-web:8891", environment.get("HTTPS_PROXY"), container);
            assertEquals("http://spire-web:8891", environment.get("http_proxy"), container);
            assertTrue(environment.get("JAVA_TOOL_OPTIONS").contains("-Dhttps.proxyHost=spire-web"), container);
            assertEquals("http://spire-web:8891", environment.get("YARN_HTTPS_PROXY"), container);
            assertEquals("/workspace", environment.get(GitSafeDirectories.VALUE_PREFIX + 0), "git's safe directory was lost");
        }
    }

    /** A variable that points at a proxy that does not exist would make every download fail by name. */
    @Test
    void aCheckWithNoWebProxyGetsNoProxyVariable() {
        Map<String, String> environment =
                environmentOf(new VerifyPods(null).checks(unit(CheckInternet.CLOSED), 60), VerifyNames.check(0));

        assertFalse(environment.containsKey("HTTPS_PROXY"));
        assertFalse(environment.containsKey("JAVA_TOOL_OPTIONS"));
        assertFalse(environment.containsKey("YARN_HTTPS_PROXY"));
    }

    /** Else its downloads would go past the proxy, and nothing answers there. */
    @Test
    void theProxyReplacesWhatACheckSetsItself() {
        Map<String, String> own = Map.of("JAVA_TOOL_OPTIONS", "-DTEST-own=1", "YARN_HTTPS_PROXY", "http://TEST-own:1", "TEST_NAME", "TEST-kept");
        ContainerSpec check = new ContainerSpec("TEST-image", List.of("TEST-one"), own, List.of());

        Map<String, String> environment = new LinkedHashMap<>();
        for (EnvVar variable : VerifyPods.environmentOf(check, VerifyPods.proxyVariables(unit(LISTED)))) {
            assertNull(environment.put(variable.getName(), variable.getValue()), variable.getName() + " is there twice");
        }

        assertFalse(environment.get("JAVA_TOOL_OPTIONS").contains("-DTEST-own"));
        assertEquals("http://spire-web:8891", environment.get("YARN_HTTPS_PROXY"));
        assertEquals("TEST-kept", environment.get("TEST_NAME"));
    }
}
