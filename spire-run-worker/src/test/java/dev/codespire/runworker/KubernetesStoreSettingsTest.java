package dev.codespire.runworker;

import dev.codespire.runtime.k8s.StorePeer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The way to a private build store, and every startup refusal of it. render.sh --self-test has the same input for the chart. */
class KubernetesStoreSettingsTest {

    private static final String BLOCK = "10.20.30.40/32";
    private static final String NAMESPACE = "test-store";
    private static final String LABELS = "app=TEST-store";
    private static final String PORT = "9000";

    /** A store on the internet needs no way of its own, and none is opened. */
    @Test
    void noStoreSettingOpensNoWay() {
        assertNull(new KubernetesStoreSettings().peer());
        assertNull(KubernetesRuntimeSettingsTest.config(KubernetesRuntimeSettingsTest.settings()).store());
    }

    @Test
    void theStoreReachesTheArmsConfig() {
        KubernetesRuntimeSettings settings = KubernetesRuntimeSettingsTest.settings();
        settings.store = block(BLOCK, PORT);

        assertEquals(StorePeer.block(BLOCK, 9000), KubernetesRuntimeSettingsTest.config(settings).store());
    }

    @Test
    void aStoreIsABlockOrThePodsOfANamespace() {
        assertEquals(StorePeer.block(BLOCK, 9000), block(" " + BLOCK + " ", PORT).peer());
        assertEquals(StorePeer.pods(NAMESPACE, Map.of("app", "TEST-store", "app.kubernetes.io/part-of", "TEST_s3.1"), 8333),
                pods(NAMESPACE, "app=TEST-store, app.kubernetes.io/part-of=TEST_s3.1", "8333").peer());
    }

    @Test
    void aBlockWithNoPortRefusesStartup() {
        KubernetesStoreSettings store = block(BLOCK, PORT);
        store.port = Optional.empty();

        assertWrongShape(store, "the build store's port is 0");
    }

    @Test
    void aPortAloneRefusesStartup() {
        KubernetesStoreSettings store = block(BLOCK, PORT);
        store.cidr = Optional.empty();

        assertWrongShape(store, "one of the two");
    }

    @Test
    void aNamespaceWithNoLabelsRefusesStartup() {
        KubernetesStoreSettings store = pods(NAMESPACE, LABELS, PORT);
        store.podLabels = Optional.empty();

        assertWrongShape(store, "needs the labels of its pods");
    }

    @Test
    void labelsWithNoNamespaceRefuseStartup() {
        KubernetesStoreSettings store = pods(NAMESPACE, LABELS, PORT);
        store.namespace = Optional.empty();

        assertWrongShape(store, "one of the two");
    }

    @Test
    void bothShapesRefuseStartup() {
        KubernetesStoreSettings store = pods(NAMESPACE, LABELS, PORT);
        store.cidr = Optional.of(BLOCK);

        assertWrongShape(store, "one of the two");
    }

    @Test
    void aPortOutsideTheRangeRefusesStartup() {
        assertWrongShape(block(BLOCK, "0"), "the build store's port is 0");
        assertWrongShape(block(BLOCK, "65536"), "the build store's port is 65536");
    }

    @Test
    void aPortThatIsNoPlainWholeNumberRefusesStartup() {
        for (String port : List.of("true", "9000.5", "09000", "+9000", "-1", "99999999999")) {
            assertRefused(block(BLOCK, port), "SPIRE_RUN_K8S_EGRESS_STORE_PORT is " + port + ",");
        }
    }

    @Test
    void aBlockHoldingAWholePrivateRangeRefusesStartup() {
        for (String wide : List.of("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "192.0.0.0/8")) {
            assertRefused(block(wide, PORT), "SPIRE_RUN_K8S_EGRESS_STORE_CIDR holds " + wide + ", which contains");
        }
        assertRefused(block("0.0.0.0/0", PORT), "SPIRE_RUN_K8S_EGRESS_STORE_CIDR holds 0.0.0.0/0, which allows every");
    }

    @Test
    void aBlockInsideLoopbackOrLinkLocalRefusesStartup() {
        for (String never : List.of("169.254.169.254/32", "127.0.0.1/32", "127.20.0.0/16")) {
            assertRefused(block(never, PORT), "SPIRE_RUN_K8S_EGRESS_STORE_CIDR holds " + never + ", which lies inside");
        }
    }

    @Test
    void aMalformedBlockRefusesStartup() {
        for (String malformed : List.of("TEST-host", "10.20.30.400/32", "10.20.30.256/32", "010.20.30.40/32",
                "10.20.30.40/33")) {
            assertRefused(block(malformed, PORT), "SPIRE_RUN_K8S_EGRESS_STORE_CIDR holds " + malformed + ",");
        }
    }

    /** The API server would refuse the policy of every proxy pod, so not one run would start. */
    @Test
    void aLabelTheClusterWouldRefuseRefusesStartup() {
        for (String value : List.of("store/main", "-store", "a".repeat(64))) {
            assertRefused(pods(NAMESPACE, "app=" + value, PORT),
                    "SPIRE_RUN_K8S_EGRESS_STORE_POD_LABELS holds app=" + value + ", whose value");
        }
        for (String key : List.of("-app", "app/", "TEST/app", "a/b/c", "a".repeat(64), "a".repeat(254) + "/app")) {
            assertRefused(pods(NAMESPACE, key + "=TEST-store", PORT),
                    "SPIRE_RUN_K8S_EGRESS_STORE_POD_LABELS holds the key " + key + ",");
        }
    }

    @Test
    void aLabelWithNoValueRefusesStartup() {
        assertRefused(pods(NAMESPACE, "app=", PORT), "SPIRE_RUN_K8S_EGRESS_STORE_POD_LABELS holds app=, which is not");
    }

    /** The longest names a cluster accepts, so the bounds above are exact. */
    @Test
    void theLongestNamesAreAccepted() {
        String name = "a".repeat(63);
        String key = "a".repeat(253) + "/" + name;

        assertEquals(StorePeer.pods(name, Map.of(key, name), 9000), pods(name, key + "=" + name, PORT).peer());
    }

    @Test
    void aNameThatNoNamespaceCanHaveRefusesStartup() {
        for (String namespace : List.of("Test-store", "test.store", "test-store-", "a".repeat(64))) {
            assertRefused(pods(namespace, LABELS, PORT), "SPIRE_RUN_K8S_EGRESS_STORE_NAMESPACE is " + namespace + ",");
        }
    }

    private static void assertWrongShape(KubernetesStoreSettings store, String reason) {
        assertRefused(store, reason);
        assertRefused(store, "Set SPIRE_RUN_K8S_EGRESS_STORE_CIDR and");
    }

    private static void assertRefused(KubernetesStoreSettings store, String expected) {
        String message = assertThrows(IllegalStateException.class, store::peer).getMessage();
        assertTrue(message.contains(expected), message);
    }

    private static KubernetesStoreSettings block(String cidr, String port) {
        KubernetesStoreSettings store = new KubernetesStoreSettings();
        store.cidr = Optional.of(cidr);
        store.port = Optional.of(port);
        return store;
    }

    private static KubernetesStoreSettings pods(String namespace, String labels, String port) {
        KubernetesStoreSettings store = new KubernetesStoreSettings();
        store.namespace = Optional.of(namespace);
        store.podLabels = Optional.of(labels);
        store.port = Optional.of(port);
        return store;
    }
}
