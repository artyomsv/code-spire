package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the checks of a verify may reach, and the variables that send a check through its proxy. */
class CheckInternetTest {

    /** For Maven 3.9 and for Maven 4: read the proxy from the system properties, and do not warn about it. */
    static final String MAVEN_OPTIONS = " -Daether.connector.http.useSystemProperties=true"
            + " -Dorg.slf4j.simpleLogger.log.org.eclipse.aether.transport.http=error"
            + " -Daether.transport.apache.useSystemProperties=true"
            + " -Dmaven.logger.log.org.eclipse.aether.transport.apache=error";

    private static final EgressPolicy LISTED = new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test"));

    @Test
    void onlyProxiedChecksHaveAProxyPolicy() {
        assertTrue(CheckInternet.through(LISTED).throughAProxy());
        assertEquals(LISTED, CheckInternet.through(LISTED).proxy());
        assertFalse(CheckInternet.AS_INSTALLED.throughAProxy());
        assertFalse(CheckInternet.CLOSED.throughAProxy());
        assertThrows(IllegalArgumentException.class, () -> new CheckInternet(CheckInternet.Kind.CLOSED, LISTED));
        assertThrows(IllegalArgumentException.class, () -> new CheckInternet(CheckInternet.Kind.PROXIED, null));
    }

    /** A proxy that is off would leave the checks with a variable that points at nothing. */
    @Test
    void theProxyOfProxiedChecksIsNeverOff() {
        assertThrows(IllegalArgumentException.class, () -> CheckInternet.through(EgressPolicy.OFF));
    }

    @Test
    void aVerifyBuiltWithoutASettingIsAsInstalled() {
        UUID attempt = UUID.randomUUID();
        String volume = VerifyUnitSpec.VOLUME_PREFIX + attempt;
        ContainerSpec prepare = new ContainerSpec("TEST-publisher", List.of("spire-verify-prepare"), Map.of(),
                List.of(Mount.readOnly("handoff", "/handoff"), Mount.writable(volume, "/workspace")));

        VerifyUnitSpec spec = new VerifyUnitSpec("TEST-run", attempt, prepare, List.of(), EnterpriseEnvironment.NONE,
                1, 1, 1, Duration.ofSeconds(60));

        assertEquals(CheckInternet.AS_INSTALLED, spec.internet());
        assertEquals(CheckInternet.CLOSED, spec.withInternet(CheckInternet.CLOSED).internet());
        assertEquals(spec.attemptId(), spec.withInternet(CheckInternet.CLOSED).attemptId());
    }

    @Test
    void everyProxyVariableNamesTheProxyInBothSpellings() {
        Map<String, String> environment = CheckProxyEnvironment.of("TEST-proxy", 8123);

        for (String name : List.of("HTTP_PROXY", "http_proxy", "HTTPS_PROXY", "https_proxy")) {
            assertEquals("http://TEST-proxy:8123", environment.get(name), name);
        }
        assertEquals("localhost,127.0.0.1,::1", environment.get("NO_PROXY"));
        assertEquals(environment.get("NO_PROXY"), environment.get("no_proxy"));
    }

    /** A variable that is added or lost here changes every check behind a proxy. */
    @Test
    void aCheckGetsTheseVariablesAndNoOther() {
        assertEquals(Set.of("HTTP_PROXY", "http_proxy", "HTTPS_PROXY", "https_proxy", "NO_PROXY", "no_proxy",
                "JAVA_TOOL_OPTIONS", "YARN_HTTP_PROXY", "YARN_HTTPS_PROXY"), CheckProxyEnvironment.of("TEST-proxy", 8123).keySet());
    }

    /** Yarn since version 2 reads only its own settings: without these it goes straight to the internet and waits. */
    @Test
    void yarnGetsTheProxyAsItsOwnSettings() {
        Map<String, String> environment = CheckProxyEnvironment.of("TEST-proxy", 8123);

        assertEquals("http://TEST-proxy:8123", environment.get("YARN_HTTP_PROXY"));
        assertEquals("http://TEST-proxy:8123", environment.get("YARN_HTTPS_PROXY"));
    }

    /** A JVM reads no proxy variable, and Maven reads the properties only when it is told to. */
    @Test
    void aJvmGetsTheProxyAsSystemProperties() {
        String options = CheckProxyEnvironment.of("TEST-proxy", 8123).get("JAVA_TOOL_OPTIONS");

        assertEquals("-Dhttp.proxyHost=TEST-proxy -Dhttp.proxyPort=8123 -Dhttps.proxyHost=TEST-proxy"
                + " -Dhttps.proxyPort=8123 -Dhttp.nonProxyHosts=localhost|127.0.0.1" + MAVEN_OPTIONS, options);
    }
}
