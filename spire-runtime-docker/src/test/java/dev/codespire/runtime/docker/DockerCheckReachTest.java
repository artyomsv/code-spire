package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EnterpriseEnvironment;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The variables of a check container, by where it sits. */
class DockerCheckReachTest {

    private static final EnterpriseEnvironment NOTHING = new EnterpriseEnvironment(List.of(), Map.of());

    @Test
    void aCheckBehindAProxyGetsItForTheToolsThatReadNoProxyVariable() {
        Map<String, String> environment = DockerCheckReach.through("TEST-network").deployment().apply(NOTHING);

        assertEquals("http://spire-egress:8888", environment.get("HTTPS_PROXY"));
        assertEquals("http://spire-egress:8888", environment.get("YARN_HTTP_PROXY"));
        assertEquals("http://spire-egress:8888", environment.get("YARN_HTTPS_PROXY"));
        assertTrue(environment.get("JAVA_TOOL_OPTIONS").contains(" -Daether.connector.http.useSystemProperties=true "),
                environment.toString());
    }

    @Test
    void aCheckWithNoProxyGetsNoVariable() {
        assertEquals(Map.of(), DockerCheckReach.CLOSED.deployment().apply(NOTHING));
        assertEquals(Map.of(), DockerCheckReach.AS_INSTALLED.deployment().apply(NOTHING));
    }
}
