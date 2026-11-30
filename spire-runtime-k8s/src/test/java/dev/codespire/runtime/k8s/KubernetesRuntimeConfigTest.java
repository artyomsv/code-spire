package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KubernetesRuntimeConfigTest {

    private static final List<String> CANARIES = List.of("192.0.2.10:9999");

    private static final String API_CANARY = "192.0.2.20:443";

    private static final String DNS = "192.0.2.53:53";

    private static KubernetesRuntimeConfig build(String namespace, String publisherImage, String egressImage,
                                                 List<String> sealCanaries, String dnsAddress) {
        return build(namespace, publisherImage, egressImage, sealCanaries, API_CANARY, dnsAddress, "kube-system");
    }

    private static KubernetesRuntimeConfig build(String namespace, String publisherImage, String egressImage,
                                                 List<String> sealCanaries, String apiCanary, String dnsAddress,
                                                 String dnsNamespace) {
        return new KubernetesRuntimeConfig(namespace, publisherImage, egressImage, sealCanaries, apiCanary,
                dnsAddress, dnsNamespace, Map.of(), List.of(), List.of(), 3, Duration.ofSeconds(5),
                Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(60), "100m", "128Mi",
                KubernetesRuntimeConfig.NodeCanary.KUBELET);
    }

    private static String refusal(List<String> sealCanaries, String apiCanary, String dnsAddress,
                                  String dnsNamespace) {
        return assertThrows(IllegalArgumentException.class, () -> build("test-ns", "TEST-publisher:TEST",
                "TEST-egress:TEST", sealCanaries, apiCanary, dnsAddress, dnsNamespace)).getMessage();
    }

    @Test
    void aValidConfigIsAccepted() {
        build("test-ns", "TEST-publisher:TEST", "TEST-egress:TEST", CANARIES, DNS);
    }

    @Test
    void aBlankNamespaceIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build(" ", "TEST-publisher:TEST", "TEST-egress:TEST", CANARIES, DNS));
    }

    @Test
    void aNullNamespaceIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build(null, "TEST-publisher:TEST", "TEST-egress:TEST", CANARIES, DNS));
    }

    @Test
    void aMissingPublisherImageIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build("test-ns", "", "TEST-egress:TEST", CANARIES, DNS));
    }

    @Test
    void aMissingEgressImageIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build("test-ns", "TEST-publisher:TEST", null, CANARIES, DNS));
    }

    @Test
    void noSealCanaryIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build("test-ns", "TEST-publisher:TEST", "TEST-egress:TEST", List.of(), DNS));
    }

    @Test
    void aBlankDnsAddressIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> build("test-ns", "TEST-publisher:TEST", "TEST-egress:TEST", CANARIES, "  "));
    }

    /** spire-seal parses its control as host:port; a bare address would make every proxy-pod seal exit 2. */
    @Test
    void aDnsAddressWithNoPortIsRefused() {
        assertTrue(refusal(CANARIES, API_CANARY, "192.0.2.53", "kube-system").contains("dnsAddress"));
        assertTrue(refusal(CANARIES, API_CANARY, "192.0.2.53:dns", "kube-system").contains("dnsAddress"));
    }

    /** M5-FR-47: the unit pod's seal always has the API server canary. */
    @Test
    void aMissingApiCanaryIsRefused() {
        assertTrue(refusal(CANARIES, null, DNS, "kube-system").contains("apiCanary"));
        assertTrue(refusal(CANARIES, " ", DNS, "kube-system").contains("apiCanary"));
    }

    /** spire-seal refuses a host-name canary with exit 2; a name that did not resolve would read as blocked. */
    @Test
    void aCanaryThatIsNotAnIpLiteralIsRefused() {
        assertTrue(refusal(List.of("TEST-canary.example:9999"), API_CANARY, DNS, "kube-system")
                .contains("seal canary"));
        assertTrue(refusal(CANARIES, "TEST-api.example:443", DNS, "kube-system").contains("apiCanary"));
        assertTrue(refusal(List.of("192.0.2.10"), API_CANARY, DNS, "kube-system").contains("seal canary"));
    }

    /** The proxy policy selects the DNS pods by their namespace's name; a null one fails every unit's create. */
    @Test
    void aMissingDnsNamespaceIsRefused() {
        assertTrue(refusal(CANARIES, API_CANARY, DNS, null).contains("dnsNamespace"));
    }

    /** Create's two start waits and its seal and init, then the unit pod's deadline (start, seal, init), salvage reads. */
    @Test
    void theHoldWindowCoversCreateAndTheSalvageDeadline() {
        KubernetesRuntimeConfig config = new KubernetesRuntimeConfig("test-ns", "TEST-publisher:TEST",
                "TEST-egress:TEST", CANARIES, API_CANARY, DNS, "kube-system", Map.of(), List.of(),
                List.of(), 3, Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(60),
                Duration.ofSeconds(100), "100m", "128Mi", KubernetesRuntimeConfig.NodeCanary.KUBELET);

        assertEquals(Duration.ofSeconds(60 * 3 + 30 * 2 + 100 * 2), config.unitHoldWindow());
    }

    @Test
    void aMissingNodeCanaryIsRefusedAndTheWitherChangesOnlyIt() {
        KubernetesRuntimeConfig config = build("test-ns", "TEST-publisher:TEST", "TEST-egress:TEST", CANARIES, DNS);

        assertThrows(NullPointerException.class, () -> config.withNodeCanary(null));
        KubernetesRuntimeConfig off = config.withNodeCanary(KubernetesRuntimeConfig.NodeCanary.NONE);
        assertEquals(KubernetesRuntimeConfig.NodeCanary.NONE, off.nodeCanary());
        assertEquals(config, off.withNodeCanary(KubernetesRuntimeConfig.NodeCanary.KUBELET));
    }
}
