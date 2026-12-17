package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.HostAlias;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.networking.v1.IPBlock;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static dev.codespire.runtime.k8s.PodFixtures.ANCHOR;
import static dev.codespire.runtime.k8s.PodFixtures.RUN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pod, the policies and the Secret that let an agent open the hosts an administrator named, and nothing private. */
class WebPodTest {

    private static final String REGISTRY = "10.20.30.40/32";

    private static final String FORGE = "10.9.9.9/32";

    private static final EgressPolicy LISTED =
            new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test", "*.cdn.example.test"));

    private static final EgressPolicy OPEN = new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of());

    /** A deployment whose forge and whose package registry have private addresses. */
    private static KubernetesRuntimeConfig config() {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(), base.egressImage(),
                base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(), base.dnsLabels(),
                List.of(FORGE), List.of(), base.sealRounds(), base.sealTimeout(), base.sealDeadline(),
                base.unitStartTimeout(), base.initTimeout(), base.agentRequestCpu(), base.agentRequestMemory(),
                base.nodeCanary()).withAgentAllowedCidrs(List.of(REGISTRY));
    }

    private static UnitContext unit(EgressPolicy web) {
        return new UnitContext(TestUnits.pushing(RUN).withWeb(web), config(), ANCHOR);
    }

    private static NetworkPolicy policy(EgressPolicy web, String name) {
        return UnitPolicies.web(unit(web)).stream().filter(p -> p.getMetadata().getName().equals(name)).findFirst()
                .orElseThrow();
    }

    private static List<String> blocksOf(NetworkPolicy policy) {
        return policy.getSpec().getEgress().stream().flatMap(rule -> rule.getTo().stream())
                .map(peer -> peer.getIpBlock()).filter(Objects::nonNull).map(IPBlock::getCidr).toList();
    }

    private static List<Integer> portsOf(List<NetworkPolicyPort> ports) {
        return ports.stream().map(port -> port.getPort().getIntVal()).toList();
    }

    /** The fetch proxy counts from pod P's start, and the web pod is awaited before the clone can begin. */
    @Test
    void theFetchProxyOutlivesTheWaitForTheWebPod() {
        long startTimeout = config().unitStartTimeout().toSeconds();

        assertEquals(startTimeout, ProxyPod.fetchProxySeconds(TestUnits.pushing(RUN).withWeb(OPEN), config())
                - ProxyPod.fetchProxySeconds(TestUnits.pushing(RUN), config()));
    }

    @Test
    void thePodIsSealedAndHoldsNothingButItsOwnConfiguration() {
        Pod pod = WebPod.of(unit(LISTED));
        Container proxy = PodFixtures.container(pod, WebPod.WEB_PROXY);

        assertEquals(UnitNames.labels(RUN, "web"), pod.getMetadata().getLabels());
        assertEquals(List.of(PodSupport.SEAL), pod.getSpec().getInitContainers().stream().map(Container::getName).toList());
        assertEquals(1, pod.getSpec().getContainers().size());
        assertEquals(1, proxy.getEnvFrom().size());
        assertEquals(UnitNames.environmentSecret(RUN, "web"), proxy.getEnvFrom().getFirst().getSecretRef().getName());
        assertTrue(proxy.getSecurityContext().getReadOnlyRootFilesystem());
        assertEquals(1, pod.getSpec().getVolumes().size());
        assertFalse(pod.getSpec().getAutomountServiceAccountToken());
    }

    /** The agent speaks plain HTTP to it, so that hop may not cross the cluster network. */
    @Test
    void thePodRunsOnItsProxyPodsNode() {
        var required = WebPod.of(unit(LISTED)).getSpec().getAffinity().getPodAffinity()
                .getRequiredDuringSchedulingIgnoredDuringExecution();

        assertEquals(UnitNames.labels(RUN, "proxy"), required.getFirst().getLabelSelector().getMatchLabels());
        assertEquals("kubernetes.io/hostname", required.getFirst().getTopologyKey());
    }

    @Test
    void onlyItsOwnUnitPodMayOpenItsOnePort() {
        NetworkPolicy web = policy(LISTED, UnitNames.webPolicy(RUN));
        NetworkPolicy unit = policy(LISTED, UnitNames.toWebPolicy(RUN));

        assertEquals(UnitNames.labels(RUN, "web"), web.getSpec().getPodSelector().getMatchLabels());
        var ingress = web.getSpec().getIngress().getFirst();
        assertEquals(1, web.getSpec().getIngress().size());
        assertEquals(UnitNames.labels(RUN, "unit"), ingress.getFrom().getFirst().getPodSelector().getMatchLabels());
        assertEquals(List.of(8891), portsOf(ingress.getPorts()));
        assertEquals(UnitNames.labels(RUN, "unit"), unit.getSpec().getPodSelector().getMatchLabels());
        assertEquals(UnitNames.labels(RUN, "web"),
                unit.getSpec().getEgress().getFirst().getTo().getFirst().getPodSelector().getMatchLabels());
        assertEquals(List.of(8891), portsOf(unit.getSpec().getEgress().getFirst().getPorts()));
    }

    /** The forge's block is the deployment's own need; an agent never gets it, and OPEN gets no private block at all. */
    @Test
    void aListReachesTheAgentsPrivateBlocksAndOpenReachesNone() {
        assertEquals(List.of("0.0.0.0/0", REGISTRY), blocksOf(policy(LISTED, UnitNames.webPolicy(RUN))));
        NetworkPolicy open = policy(OPEN, UnitNames.webPolicy(RUN));
        assertEquals(List.of("0.0.0.0/0"), blocksOf(open));
        assertEquals(UnitPolicies.PRIVATE_RANGES, open.getSpec().getEgress().get(1).getTo().getFirst().getIpBlock().getExcept());
        assertEquals(List.of(443, 80), portsOf(open.getSpec().getEgress().get(1).getPorts()));
    }

    private static Optional<Map<String, String>> configurationOf(RunUnitSpec spec) {
        return UnitSecrets.of(spec, config(), ANCHOR).stream()
                .filter(secret -> secret.getMetadata().getName().equals(UnitNames.environmentSecret(RUN, "web")))
                .map(Secret::getData).findFirst();
    }

    private static String decoded(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    @Test
    void aListIsTheProxysFilterAndOpenHasNone() {
        Map<String, String> listed = configurationOf(unit(LISTED).spec()).orElseThrow();
        Map<String, String> open = configurationOf(unit(OPEN).spec()).orElseThrow();

        assertTrue(decoded(listed.get("SPIRE_EGRESS_CONF")).startsWith("Port 8891\n"));
        assertTrue(decoded(listed.get("SPIRE_EGRESS_CONF")).contains("FilterDefaultDeny Yes"));
        assertEquals("^.*\\.cdn\\.example\\.test$\n^registry\\.example\\.test$", decoded(listed.get("SPIRE_EGRESS_FILTER")));
        assertFalse(decoded(open.get("SPIRE_EGRESS_CONF")).contains("Filter"));
    }

    /** The model proxy's own list stays what the harness declares. */
    @Test
    void theModelsWayOutIsNotWidened() {
        Map<String, String> egress = UnitSecrets.of(unit(LISTED).spec(), config(), ANCHOR).stream()
                .filter(secret -> secret.getMetadata().getName().equals(UnitNames.environmentSecret(RUN, "egress")))
                .map(Secret::getData).findFirst().orElseThrow();
        assertEquals("^api\\.test-vendor\\.example$", decoded(egress.get("SPIRE_EGRESS_FILTER")));
    }

    @Test
    void theAgentFindsTheProxyByName() {
        DiskHandoff disk = new DiskHandoff(null, "test-ns", PublishSettings.DEFAULTS);
        Pod pod = UnitPod.withWebProxy(UnitPod.of(unit(LISTED), PodFixtures.PROXY_IP, disk), "198.51.100.8");

        assertEquals(List.of(PodFixtures.PROXY_IP, "198.51.100.8"),
                pod.getSpec().getHostAliases().stream().map(HostAlias::getIp).toList());
        assertEquals(List.of("spire-web"), pod.getSpec().getHostAliases().getLast().getHostnames());
    }

    @Test
    void aUnitWithoutTheSettingHasNoWebSecret() {
        RunUnitSpec plain = TestUnits.pushing(RUN);

        assertNull(plain.web());
        assertTrue(configurationOf(plain).isEmpty());
        assertEquals(Optional.empty(), UnitRefusals.of(plain));
        assertEquals(Optional.empty(), UnitRefusals.of(plain.withWeb(OPEN)));
    }

    /** A review may hold a stranger's code, so the arm refuses it even if the worker ever asked. */
    @Test
    void aUnitThatDoesNotPushIsRefused() {
        assertEquals(Optional.of("agent_internet_only_for_code"),
                UnitRefusals.of(TestUnits.proxiedReview(RUN).withWeb(LISTED)));
    }

    @Test
    void aDeploymentBehindACorporateProxyIsRefused() {
        RunUnitSpec plain = TestUnits.pushing(RUN);
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", "http://TEST-proxy:3128"));
        RunUnitSpec behind = new RunUnitSpec(RUN, plain.init(), plain.agent(), plain.publisher(), corporate, plain.egress(),
                plain.modelProxy(), plain.memoryBytes(), plain.nanoCpus(), plain.diskBytes(), plain.wallClock(), null,
                plain.fetchHosts(), LISTED);

        assertEquals(Optional.of("agent_internet_behind_corporate_proxy"), UnitRefusals.of(behind));
    }
}
