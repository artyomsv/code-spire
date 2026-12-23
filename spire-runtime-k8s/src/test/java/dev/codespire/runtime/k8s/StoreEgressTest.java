package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.EgressPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which pods may open a build store on a private address or in the cluster: only the ones that run trusted code. */
class StoreEgressTest {
    private static final String RUN = PodFixtures.RUN;
    private static final String ADDRESS = "10.20.30.40/32";
    private static final int PORT = 34333;
    private static final StorePeer BLOCK = StorePeer.block(ADDRESS, PORT);
    private static final StorePeer PODS = StorePeer.pods("test-store", Map.of("app", "TEST-store"), 8333);

    private static UnitContext unit(StorePeer store) {
        return new UnitContext(TestUnits.held(RUN), PodFixtures.CONFIG.withStore(store), PodFixtures.ANCHOR);
    }

    private static VerifyUnit verify(StorePeer store) {
        CheckInternet listed = CheckInternet.through(
                new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test")));
        return new VerifyUnit(VerifyMocks.spec("TEST-one").withInternet(listed), PodFixtures.CONFIG.withStore(store),
                PodFixtures.ANCHOR);
    }

    /** The proxy pod, the publishers that run after the agent, and the pod that rebuilds a checkpoint. */
    private static List<NetworkPolicy> trusted(StorePeer store) {
        UnitContext unit = unit(store);
        List<NetworkPolicy> policies = new ArrayList<>();
        policies.add(UnitPolicies.proxy(RUN, unit.config(), unit.anchor()));
        for (LatePublisher kind : LatePublisher.values()) {
            policies.add(UnitPolicies.late(unit, RUN, kind));
        }
        policies.add(VerifyPolicies.prepare(verify(store)));
        return policies;
    }

    private static NetworkPolicyEgressRule last(NetworkPolicy policy) {
        return policy.getSpec().getEgress().getLast();
    }

    @Test
    void aBlockIsOneMoreRuleOnTheStoresPortAlone() {
        for (NetworkPolicy policy : trusted(BLOCK)) {
            String name = policy.getMetadata().getName();
            assertEquals(1, last(policy).getTo().size(), name);
            assertEquals(ADDRESS, last(policy).getTo().getFirst().getIpBlock().getCidr(), name);
            assertEquals(List.of(PORT), last(policy).getPorts().stream().map(port -> port.getPort().getIntVal()).toList(), name);
        }
    }

    /** One peer with both selectors: two peers would open every pod of the namespace, and that label in every namespace. */
    @Test
    void aStoreInTheClusterIsItsPodsInItsNamespace() {
        for (NetworkPolicy policy : trusted(PODS)) {
            String name = policy.getMetadata().getName();
            assertEquals(1, last(policy).getTo().size(), name);
            assertEquals(Map.of("kubernetes.io/metadata.name", "test-store"),
                    last(policy).getTo().getFirst().getNamespaceSelector().getMatchLabels(), name);
            assertEquals(Map.of("app", "TEST-store"),
                    last(policy).getTo().getFirst().getPodSelector().getMatchLabels(), name);
        }
    }

    /** They run an agent's code, or carry what it asks for. */
    @Test
    void noPodOfUntrustedCodeAndNoWebProxyMayOpenTheStore() {
        UnitContext unit = unit(BLOCK);
        UnitContext web = new UnitContext(unit.spec().withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())),
                unit.config(), unit.anchor());
        List<NetworkPolicy> untrusted = new ArrayList<>(UnitPolicies.web(web));
        untrusted.add(UnitPolicies.unit(RUN, unit.config(), unit.anchor()));
        untrusted.add(VerifyPolicies.checks(verify(BLOCK)));
        untrusted.add(VerifyPolicies.web(verify(BLOCK)));

        for (NetworkPolicy policy : untrusted) {
            String rendered = Serialization.asJson(policy);
            assertFalse(rendered.contains(ADDRESS) || rendered.contains(String.valueOf(PORT)), policy.getMetadata().getName());
        }
    }

    @Test
    void aStoreThatIsNeitherABlockNorPodsOrIsBothIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> StorePeer.block(" ", PORT));
        assertThrows(IllegalArgumentException.class, () -> new StorePeer(ADDRESS, "test-store", Map.of("app", "TEST"), PORT));
        assertThrows(IllegalArgumentException.class, () -> StorePeer.pods("test-store", Map.of(), PORT),
                "a namespace alone would open every pod in it");
        assertThrows(IllegalArgumentException.class, () -> new StorePeer(ADDRESS, null, Map.of("app", "TEST"), PORT));
        assertThrows(IllegalArgumentException.class, () -> StorePeer.block(ADDRESS, 0));
        assertThrows(IllegalArgumentException.class, () -> StorePeer.block(ADDRESS, 65_536));
    }

    @Test
    void everyOtherSettingKeepsTheStore() {
        KubernetesRuntimeConfig config = PodFixtures.CONFIG.withStore(BLOCK);

        assertEquals(BLOCK, config.withPublish(PublishSettings.DEFAULTS).store());
        assertEquals(BLOCK, config.withAgentAllowedCidrs(List.of()).store());
        assertEquals(BLOCK, config.withNodeCanary(KubernetesRuntimeConfig.NodeCanary.NONE).store());
    }
}
