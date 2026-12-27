package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The configuration the egress proxy is handed, without a daemon: the mode, the declared hosts, and the corporate
 * upstream as tinyproxy's directive can and cannot carry it.
 */
class TinyproxyConfigTest {

    /** A Docker unit's egress proxy: its port, for clients of its internal network only. */
    private static final TinyproxyConfig.Listener ON_A_SUBNET =
            new TinyproxyConfig.Listener(EgressPolicy.PROXY_PORT, "172.30.0.0/16");

    @Test
    void reportModeHasNoFilterAndEnforceDeniesByDefault() {
        String report = TinyproxyConfig.configFor(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()),
                EnterpriseEnvironment.NONE, ON_A_SUBNET);
        String enforce = TinyproxyConfig.configFor(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("api.openai.com")),
                EnterpriseEnvironment.NONE, ON_A_SUBNET);

        assertTrue(report.contains("Allow 172.30.0.0/16"), report);
        assertTrue(report.contains("Port 8888"), report);
        assertTrue(report.contains("ConnectPort 443") && report.contains("ConnectPort 80"), report);
        assertTrue(report.contains("LogLevel Connect"), report);
        // A named LogFile, /dev/stdout included, is refused by tinyproxy's create_file_safely and the log goes to a
        // syslog the container does not have. With none, tinyproxy writes to stdout, which is what egressOf reads.
        assertFalse(report.contains("LogFile"), report);
        assertFalse(report.contains("Syslog"), report);
        assertFalse(report.contains("Filter"), report);
        assertTrue(enforce.contains("Filter \"/tmp/filter\""), enforce);
        assertTrue(enforce.contains("FilterDefaultDeny Yes"), enforce);
        assertFalse(report.contains("Upstream"), "no corporate proxy, no upstream: " + report);
    }

    @Test
    void aListenerWithNoAllowServesAnyClientOnItsOwnPort() {
        EgressPolicy enforce = new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("api.openai.com"));

        String config = TinyproxyConfig.configFor(enforce, EnterpriseEnvironment.NONE,
                new TinyproxyConfig.Listener(8889, null));

        assertTrue(config.contains("Port 8889"), config);
        assertFalse(config.contains("Allow"), config);
        assertTrue(config.contains("FilterDefaultDeny Yes"), config);
    }

    @Test
    void aListenerWithAnAllowLimitsClients() {
        String config = TinyproxyConfig.configFor(EgressPolicy.OFF, EnterpriseEnvironment.NONE,
                new TinyproxyConfig.Listener(8888, "127.0.0.1"));

        assertTrue(config.contains("Port 8888"), config);
        assertTrue(config.contains("Allow 127.0.0.1"), config);
    }

    private static String withStore(String link, EnterpriseEnvironment enterprise) {
        ContainerSpec clone = new ContainerSpec("TEST-image:TEST", List.of(),
                Map.of(StoreLink.VARIABLE, link, StoreLink.ADDRESS, "10.0.0.5"), List.of());
        String config = TinyproxyConfig.configFor(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("test-store.example")),
                enterprise, new TinyproxyConfig.Listener(8889, null));
        String extended = TinyproxyConfig.withStore(config, StoreLink.of(clone).orElseThrow());
        assertTrue(extended.startsWith(config), extended);
        assertFalse(extended.contains("TEST-signature"), extended);
        return extended.substring(config.length());
    }

    @Test
    void onlyAStoreOnItsOwnPortOpensOneMore() {
        assertEquals("", withStore("https://test-store.example/TEST?X=TEST-signature", EnterpriseEnvironment.NONE));
        assertEquals("", withStore("http://test-store.example/TEST?X=TEST-signature", EnterpriseEnvironment.NONE));
        assertEquals("\nConnectPort 9000",
                withStore("http://test-store.example:9000/TEST?X=TEST-signature", EnterpriseEnvironment.NONE));
    }

    /** A store without TLS is asked directly, by the address that the clone names. */
    @Test
    void aPlainStoreIsNeverAskedThroughTheCorporateProxy() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", "http://TEST-proxy:3128"));

        assertEquals("\nUpstream none \"10.0.0.5\"", withStore("http://test-store.example/TEST?X=TEST-signature", corporate));
        assertEquals("", withStore("https://test-store.example/TEST?X=TEST-signature", corporate));
    }

    @Test
    void theFilterAnchorsEachDeclaredHostExactly() {
        assertEquals("^api\\.openai\\.com$\n^chatgpt\\.com$", TinyproxyConfig.filterFor(
                new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("chatgpt.com", "api.openai.com"))));
    }

    /** {@code ^.+} let nothing through on the real proxy, whose patterns are basic ones. */
    @Test
    void everyNameBelowAHostIsABasicPattern() {
        assertEquals("^.*\\.example\\.test$", TinyproxyConfig.filterFor(
                new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("*.Example.test"))));
        assertThrows(IllegalArgumentException.class, () -> new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("a.*.test")));
    }

    @Test
    void theProxyChainsToTheCorporateProxyAndHonoursItsExceptions() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of(
                "HTTPS_PROXY", "http://TEST-user:TEST-pass@TEST-proxy:3128/",
                "NO_PROXY", "intranet.example.test, .corp.example.test"));

        String config = TinyproxyConfig.configFor(EgressPolicy.OFF, corporate, ON_A_SUBNET);

        assertTrue(config.contains("Upstream http TEST-user:TEST-pass@TEST-proxy:3128"), config);
        assertTrue(config.contains("Upstream none \"intranet.example.test\""), config);
        assertTrue(config.contains("Upstream none \".corp.example.test\""), config);
    }

    /**
     * tinyproxy has no TLS to its upstream, so an https:// corporate proxy cannot be chained. Writing it as
     * {@code Upstream http} would send CONNECT and the proxy credential in clear text to a port that expects TLS:
     * refused, naming the setting, and without quoting the credential.
     */
    @Test
    void anHttpsCorporateProxyIsRefusedNeverDowngradedToPlainHttp() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of(
                "HTTPS_PROXY", "https://TEST-user:TEST-pass@TEST-proxy.example.test:8443"));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> TinyproxyConfig.configFor(EgressPolicy.OFF, corporate, ON_A_SUBNET));

        assertTrue(refused.getMessage().contains("SPIRE_RUN_HTTPS_PROXY"), refused.getMessage());
        assertTrue(refused.getMessage().contains("https"), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-pass"), "the refusal must not quote the credential");
    }

    /**
     * tinyproxy builds Basic authentication from the Upstream directive as written, so a percent-encoded password
     * must reach it decoded, as the corporate transport already decodes it. '+' is a plus, not a space.
     */
    @Test
    void anEncodedProxyCredentialIsDecodedForTheUpstream() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of(
                "HTTPS_PROXY", "http://TEST-user:TEST-p%25ss+word@TEST-proxy:3128"));

        String config = TinyproxyConfig.configFor(EgressPolicy.OFF, corporate, ON_A_SUBNET);

        assertTrue(config.contains("Upstream http TEST-user:TEST-p%ss+word@TEST-proxy:3128"), config);
    }

    /**
     * What tinyproxy's directive cannot hold is refused rather than rendered into a line it would parse differently:
     * a ':' in the user name, an '@' in the password, whitespace or a quote anywhere.
     */
    @Test
    void aCredentialTheUpstreamDirectiveCannotHoldIsRefused() {
        for (String url : List.of("http://TEST%3Auser:TEST-pass@TEST-proxy:3128",
                "http://TEST-user:TEST-p%40ss@TEST-proxy:3128",
                "http://TEST-user:TEST-p%20ss@TEST-proxy:3128",
                "http://TEST-user:TEST-p%22ss@TEST-proxy:3128")) {
            EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", url));

            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> TinyproxyConfig.configFor(EgressPolicy.OFF, corporate, ON_A_SUBNET), url);
            assertFalse(refused.getMessage().contains("TEST-p"), "the refusal must not quote the credential: " + url);
        }
    }

    @Test
    void aCorporateProxyThatCannotBeChainedIsRefusedRatherThanIgnored() {
        EnterpriseEnvironment corporate = new EnterpriseEnvironment(List.of(), Map.of("HTTPS_PROXY", "http://TEST-proxy"));

        assertThrows(IllegalArgumentException.class,
                () -> TinyproxyConfig.configFor(EgressPolicy.OFF, corporate, ON_A_SUBNET));
    }
}
