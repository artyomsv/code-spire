package dev.codespire.runworker;

import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import dev.codespire.runtime.k8s.StorePeer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The cluster arm's settings, from configuration and the worker's own pod, and every startup refusal they make. */
class KubernetesRuntimeSettingsTest {

    private static final Map<String, String> POD_ENVIRONMENT =
            Map.of("KUBERNETES_SERVICE_HOST", "10.96.0.1", "KUBERNETES_SERVICE_PORT", "443");

    private static final String RESOLV_CONF = "search TEST-app.svc.cluster.local\nnameserver 10.96.0.10\n"
            + "nameserver 10.96.0.11\noptions ndots:5\n";

    /** Shared with {@link KubernetesSealSettingsTest}. */
    static KubernetesRuntimeSettings settings() {
        KubernetesRuntimeSettings settings = new KubernetesRuntimeSettings();
        settings.namespace = Optional.of("TEST-runs");
        settings.ownNamespace = Optional.of("TEST-app");
        settings.podIp = Optional.of("10.0.0.7");
        settings.seal = sealSettings();
        settings.extraCidrs = Optional.empty();
        settings.store = new KubernetesStoreSettings();
        settings.deniedCidrs = Optional.empty();
        settings.dnsNamespace = "kube-system";
        settings.dnsLabels = Optional.of("k8s-app=kube-dns");
        settings.unitStartTimeout = Duration.ofSeconds(300);
        settings.initTimeout = Duration.ofSeconds(300);
        settings.diskSize = "2Gi";
        settings.storageClass = Optional.empty();
        settings.publishTimeout = Duration.ofSeconds(600);
        settings.requestCpu = "250m";
        settings.requestMemory = "1Gi";
        settings.publisherImage = "TEST-registry.example/TEST-publisher:1";
        settings.egressImage = "TEST-registry.example/TEST-egress:1";
        settings.credentialProxyMode = CredentialProxyMode.REVIEWS;
        settings.modelProxyImage = "TEST-registry.example/TEST-model-proxy:1";
        return settings;
    }

    /** The seal's defaults from application.yml. */
    static KubernetesSealSettings sealSettings() {
        KubernetesSealSettings seal = new KubernetesSealSettings();
        seal.canaryPort = 34084;
        seal.extraCanaries = Optional.empty();
        seal.rounds = 5;
        seal.timeout = Duration.ofMillis(500);
        seal.deadline = Duration.ofSeconds(60);
        seal.nodeCanary = "kubelet";
        return seal;
    }

    static KubernetesRuntimeConfig config(KubernetesRuntimeSettings settings) {
        return settings.config(POD_ENVIRONMENT, RESOLV_CONF);
    }

    static String refusal(KubernetesRuntimeSettings settings) {
        return assertThrows(IllegalStateException.class, () -> config(settings)).getMessage();
    }

    /** M5-FR-37: the units' namespace never holds the worker's own credentials. */
    @Test
    void theRunNamespaceMayNotBeTheWorkersOwn() {
        KubernetesRuntimeSettings settings = settings();
        settings.namespace = Optional.of("TEST-app");

        String message = refusal(settings);

        assertTrue(message.contains("SPIRE_RUN_K8S_NAMESPACE"), message);
    }

    @Test
    void theWorkerCanaryIsItsPodIpAndCanaryPort() {
        assertEquals(List.of("10.0.0.7:34084"), config(settings()).sealCanaries());
    }

    @Test
    void theDeploymentsExtraCanariesFollowTheWorkersOwn() {
        KubernetesRuntimeSettings settings = settings();
        settings.seal.extraCanaries = Optional.of(List.of("10.0.0.8:80"));

        assertEquals(List.of("10.0.0.7:34084", "10.0.0.8:80"), config(settings).sealCanaries());
    }

    @Test
    void theApiCanaryComesFromTheServiceVariables() {
        assertEquals("10.96.0.1:443", config(settings()).apiCanary());
    }

    @Test
    void aWorkerOutsideAPodRefusesStartupNamingTheServiceVariable() {
        String message = assertThrows(IllegalStateException.class,
                () -> settings().config(Map.of(), RESOLV_CONF)).getMessage();

        assertTrue(message.contains("KUBERNETES_SERVICE_HOST"), message);
    }

    @Test
    void theDnsAddressIsTheFirstNameserverOfResolvConf() {
        assertEquals("10.96.0.10:53", config(settings()).dnsAddress());
    }

    @Test
    void theDnsLabelsAreKeyValuePairs() {
        assertEquals(Map.of("k8s-app", "kube-dns"), config(settings()).dnsLabels());

        KubernetesRuntimeSettings settings = settings();
        settings.dnsLabels = Optional.of("TEST-no-value");
        assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_DNS_LABELS"));
    }

    @Test
    void aMissingPodIpRefusesStartup() {
        KubernetesRuntimeSettings settings = settings();
        settings.podIp = Optional.empty();

        String message = refusal(settings);

        assertTrue(message.contains("SPIRE_RUN_POD_IP"), message);
    }

    @Test
    void theUnitImagesComeFromTheExistingKeys() {
        KubernetesRuntimeConfig config = config(settings());

        assertEquals("TEST-registry.example/TEST-publisher:1", config.publisherImage());
        assertEquals("TEST-registry.example/TEST-egress:1", config.egressImage());
        assertEquals("TEST-runs", config.namespace());
        assertEquals(Duration.ofSeconds(300), config.initTimeout());
    }

    /** describeImage refuses latest and untagged images when a run starts; here they refuse startup instead. */
    @Test
    void aFloatingUnitImageRefusesStartupNamingItsVariable() {
        for (String floating : new String[] {"TEST-registry.example/TEST-publisher", "TEST-publisher:latest",
                "localhost:5000/TEST-publisher"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.publisherImage = floating;
            assertTrue(refusal(settings).contains("SPIRE_PUBLISHER_IMAGE"), floating);
        }
        KubernetesRuntimeSettings egress = settings();
        egress.egressImage = "TEST-egress:latest";
        assertTrue(refusal(egress).contains("SPIRE_RUN_EGRESS_IMAGE"));

        KubernetesRuntimeSettings modelProxy = settings();
        modelProxy.modelProxyImage = "TEST-model-proxy";
        assertTrue(refusal(modelProxy).contains("SPIRE_RUN_CREDENTIAL_PROXY_IMAGE"));
    }

    @Test
    void aVersionedOrDigestPinnedImageIsAccepted() {
        KubernetesRuntimeSettings settings = settings();
        settings.publisherImage = "localhost:5000/TEST-publisher@sha256:" + "a".repeat(64);
        settings.egressImage = "localhost:5000/TEST-egress:1.2.3";

        assertDoesNotThrow(() -> config(settings));
    }

    /** With the credential proxy off no unit runs the model proxy, so its image is not read. */
    @Test
    void theModelProxyImageIsNotCheckedWhenTheProxyIsOff() {
        KubernetesRuntimeSettings settings = settings();
        settings.credentialProxyMode = CredentialProxyMode.OFF;
        settings.modelProxyImage = "TEST-model-proxy:latest";

        assertDoesNotThrow(() -> config(settings));
    }

    /** A forge on a private address is what the setting is for: a narrow block inside a private range is allowed. */
    @Test
    void aNarrowPrivateBlockMayBeAllowed() {
        KubernetesRuntimeSettings settings = settings();
        settings.extraCidrs = Optional.of(List.of("10.20.30.40/32", "192.168.6.0/24"));

        assertEquals(List.of("10.20.30.40/32", "192.168.6.0/24"), config(settings).extraAllowedCidrs());
    }

    /** A package registry's block is an agent's, and not the proxy pod's; the forge's is the other way round. */
    @Test
    void anAgentsBlockIsItsOwnAndAsNarrow() {
        KubernetesRuntimeSettings settings = settings();
        settings.agentCidrs = Optional.of(List.of("10.20.30.40/32"));

        assertEquals(List.of("10.20.30.40/32"), config(settings).agentAllowedCidrs());
        assertEquals(List.of(), config(settings).extraAllowedCidrs());
        settings.agentCidrs = Optional.of(List.of("10.0.0.0/8"));
        assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_AGENT_CIDRS"));
    }

    /** A store on the internet needs no way of its own, and none is opened. */
    @Test
    void noStoreSettingOpensNoWay() {
        assertNull(config(settings()).store());
    }

    @Test
    void aStoreIsABlockOrThePodsOfANamespace() {
        KubernetesRuntimeSettings settings = settings();
        settings.store.cidr = Optional.of(" 10.20.30.40/32 ");
        settings.store.port = Optional.of(9000);
        assertEquals(StorePeer.block("10.20.30.40/32", 9000), config(settings).store());

        settings.store = new KubernetesStoreSettings();
        settings.store.namespace = Optional.of("test-store");
        settings.store.podLabels = Optional.of("app=TEST-store,part=TEST-s3");
        settings.store.port = Optional.of(8333);
        assertEquals(StorePeer.pods("test-store", Map.of("app", "TEST-store", "part", "TEST-s3"), 8333),
                config(settings).store());
    }

    @Test
    void aStoreOfHalfAShapeRefusesStartup() {
        for (KubernetesStoreSettings half : List.of(store("10.20.30.40/32", null, null, null),
                store(null, null, null, 9000), store(null, "test-store", null, 9000),
                store(null, null, "app=TEST-store", 9000), store("10.20.30.40/32", "test-store", "app=TEST-store", 9000),
                store("10.20.30.40/32", null, null, 65_536))) {
            KubernetesRuntimeSettings settings = settings();
            settings.store = half;

            assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_STORE_CIDR and"), refusal(settings));
        }
    }

    @Test
    void aStoreBlockHoldingAWholePrivateRangeRefusesStartup() {
        for (String wide : List.of("10.0.0.0/8", "192.168.0.0/16", "0.0.0.0/0", "169.254.169.254/32", "TEST-host")) {
            KubernetesRuntimeSettings settings = settings();
            settings.store = store(wide, null, null, 9000);

            assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_STORE_CIDR holds"), refusal(settings));
        }
    }

    private static KubernetesStoreSettings store(String cidr, String namespace, String labels, Integer port) {
        KubernetesStoreSettings store = new KubernetesStoreSettings();
        store.cidr = Optional.ofNullable(cidr);
        store.namespace = Optional.ofNullable(namespace);
        store.podLabels = Optional.ofNullable(labels);
        store.port = Optional.ofNullable(port);
        return store;
    }

    @Test
    void anAllowedBlockOfEveryAddressRefusesStartup() {
        for (String every : new String[] {"0.0.0.0/0", "10.20.30.40/0"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.extraCidrs = Optional.of(List.of(every));
            assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"), every);
        }
    }

    @Test
    void anAllowedBlockHoldingAWholePrivateRangeRefusesStartup() {
        for (String wide : new String[] {"10.0.0.0/8", "172.16.0.0/12", "0.0.0.0/1", "192.168.0.0/16"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.extraCidrs = Optional.of(List.of(wide));
            String message = refusal(settings);
            assertTrue(message.contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"), message);
            assertTrue(message.contains("private range"), message);
        }
    }

    @Test
    void aMalformedAllowedBlockRefusesStartup() {
        KubernetesRuntimeSettings settings = settings();
        settings.extraCidrs = Optional.of(List.of("TEST-forge.example"));

        assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"));
    }

    @Test
    void aMalformedPrefixOrAddressRefusesStartup() {
        for (String malformed : new String[] {"10.20.30.40/33", "10.20.30/24", "10.20.30.400/32", "10.20.30.40/x"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.extraCidrs = Optional.of(List.of(malformed));
            assertTrue(refusal(settings).contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"), malformed);
        }
    }

    /** The unit policies carry IPv4 blocks only, so an IPv6 block would be silently meaningless. */
    @Test
    void anIpv6AllowedBlockRefusesStartup() {
        for (String ipv6 : new String[] {"fd00::1/128", "::/0"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.extraCidrs = Optional.of(List.of(ipv6));
            String message = refusal(settings);
            assertTrue(message.contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"), message);
            assertTrue(message.contains("IPv6"), message);
        }
    }

    /** Cloud metadata answers on 169.254.169.254, and loopback is the node's own: no forge lives in either. */
    @Test
    void anAllowedBlockInsideLinkLocalOrLoopbackRefusesStartup() {
        for (String never : new String[] {"169.254.169.254/32", "169.254.0.0/16", "127.0.0.1/32", "127.0.0.0/8"}) {
            KubernetesRuntimeSettings settings = settings();
            settings.extraCidrs = Optional.of(List.of(never));
            String message = refusal(settings);
            assertTrue(message.contains("SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS"), message);
            assertTrue(message.contains("may never reach"), message);
        }
    }

    /** The denied blocks go into the proxy policy's except list; the API server rejects a malformed one on every unit. */
    @Test
    void aMalformedDeniedBlockIsRefusedAtStartup() {
        for (String block : List.of("203.0.113.0", "203.0.113.0/40", "2001:db8::/32", "TEST-block/24")) {
            KubernetesRuntimeSettings settings = settings();
            settings.deniedCidrs = Optional.of(List.of(block));

            String message = refusal(settings);

            assertTrue(message.contains("SPIRE_RUN_K8S_EGRESS_DENIED_CIDRS"), message);
        }
    }

    @Test
    void aWellFormedDeniedBlockReachesTheConfig() {
        KubernetesRuntimeSettings settings = settings();
        settings.deniedCidrs = Optional.of(List.of("203.0.113.0/24"));

        assertEquals(List.of("203.0.113.0/24"), config(settings).extraDeniedCidrs());
    }

    /** spire-seal refuses a host-name canary with exit 2, which would fail every run at its seal. */
    @Test
    void anExtraCanaryThatIsNotIpAndPortIsRefusedAtStartup() {
        for (String canary : List.of("TEST-canary.example:80", "10.0.0.8", "10.0.0.8:http")) {
            KubernetesRuntimeSettings settings = settings();
            settings.seal.extraCanaries = Optional.of(List.of(canary));

            String message = refusal(settings);

            assertTrue(message.contains("SPIRE_RUN_K8S_SEAL_CANARIES"), message);
        }
    }
}
