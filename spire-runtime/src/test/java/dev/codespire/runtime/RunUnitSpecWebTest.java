package dev.codespire.runtime;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What the agent of a unit with a model proxy may open beside its model. */
class RunUnitSpecWebTest {

    private static final EgressPolicy LISTED = new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("registry.example.test"));

    private static ContainerSpec container(Map<String, String> environment) {
        return new ContainerSpec("acme/tool:1", List.of("run"), environment, List.of());
    }

    private static RunUnitSpec direct(ContainerSpec agent) {
        return new RunUnitSpec("run_1", container(Map.of()), agent, container(Map.of()), EnterpriseEnvironment.NONE,
                new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("api.example.test")), 1024, 1024, 1024, Duration.ofMinutes(1));
    }

    private static RunUnitSpec proxied(ContainerSpec agent) {
        return direct(agent).withModelProxy(container(Map.of()));
    }

    private static RunUnitSpec proxied() {
        return proxied(container(Map.of()));
    }

    @Test
    void theAgentGetsTheWebProxyForEverythingButItsModelAndItself() {
        RunUnitSpec unit = proxied().withWeb(LISTED);
        Map<String, String> agent = unit.environmentFor(unit.agent());

        for (String name : List.of("HTTP_PROXY", "http_proxy", "HTTPS_PROXY", "https_proxy")) {
            assertEquals("http://spire-web:8891", agent.get(name));
        }
        assertEquals("spire-model,localhost,127.0.0.1,::1", agent.get("NO_PROXY"));
        assertEquals("spire-model,localhost,127.0.0.1,::1", agent.get("no_proxy"));
        assertEquals("http://spire-egress:8888", unit.environmentFor(unit.modelProxy()).get("HTTPS_PROXY"));
    }

    /** A JVM and Yarn read no proxy variable, so a build tool in a plan step gets the web proxy in its own way. */
    @Test
    void aBuildToolThatReadsNoProxyVariableGetsTheWebProxyToo() {
        RunUnitSpec unit = proxied().withWeb(LISTED);

        assertEquals("-Dhttp.proxyHost=spire-web -Dhttp.proxyPort=8891 -Dhttps.proxyHost=spire-web -Dhttps.proxyPort=8891"
                        + " -Dhttp.nonProxyHosts=spire-model|localhost|127.0.0.1"
                        + " -Daether.connector.http.useSystemProperties=true",
                unit.environmentFor(unit.agent()).get("JAVA_TOOL_OPTIONS"));
        assertFalse(unit.environmentFor(unit.modelProxy()).containsKey("JAVA_TOOL_OPTIONS"),
                "the model proxy is a JVM too, and it is not behind the web proxy");
        assertEquals("http://spire-web:8891", unit.environmentFor(unit.agent()).get("YARN_HTTP_PROXY"));
        assertEquals("http://spire-web:8891", unit.environmentFor(unit.agent()).get("YARN_HTTPS_PROXY"));
    }

    @Test
    void withoutItTheAgentHasNoProxy() {
        assertNull(proxied().web());
        assertFalse(proxied().environmentFor(proxied().agent()).containsKey("JAVA_TOOL_OPTIONS"));
        assertFalse(proxied().environmentFor(proxied().agent()).containsKey("HTTPS_PROXY"));
        assertFalse(proxied().environmentFor(proxied().agent()).containsKey("YARN_HTTPS_PROXY"));
    }

    @Test
    void itNeedsAModelProxyAndAMode() {
        assertThrows(IllegalArgumentException.class, () -> direct(container(Map.of())).withWeb(LISTED));
        assertThrows(IllegalArgumentException.class, () -> proxied().withWeb(EgressPolicy.OFF));
    }

    @Test
    void aProxyVariableOfTheAgentsOwnIsRefused() {
        for (String name : List.of("HTTPS_PROXY", "JAVA_TOOL_OPTIONS", "YARN_HTTP_PROXY", "YARN_HTTPS_PROXY")) {
            RunUnitSpec unit = proxied().withAgent(container(Map.of(name, "http://TEST-own:1")));

            assertThrows(IllegalArgumentException.class, () -> unit.withWeb(LISTED), name);
        }
    }

    @Test
    void theOtherWithersKeepIt() {
        RunUnitSpec with = proxied().withWeb(LISTED);

        for (RunUnitSpec rebuilt : List.of(with.withInit(with.init()), with.withAgent(with.agent()),
                with.withPublisher(with.publisher()), with.withModelProxy(with.modelProxy()), with.withInputs(null),
                with.withFetchHosts(Set.of("forge.example.test")))) {
            assertEquals(LISTED, rebuilt.web());
        }
    }
}
