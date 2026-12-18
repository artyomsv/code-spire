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

    /** A JVM reads no proxy variable: without these a Gradle check downloads nothing behind the proxy. */
    @Test
    void aJvmGetsTheProxyAsSystemProperties() {
        String options = CheckProxyEnvironment.of("TEST-proxy", 8123).get("JAVA_TOOL_OPTIONS");

        assertEquals("-Dhttp.proxyHost=TEST-proxy -Dhttp.proxyPort=8123 -Dhttps.proxyHost=TEST-proxy"
                + " -Dhttps.proxyPort=8123 -Dhttp.nonProxyHosts=localhost|127.0.0.1", options);
    }
}
