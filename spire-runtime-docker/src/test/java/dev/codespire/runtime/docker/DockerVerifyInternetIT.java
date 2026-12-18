package dev.codespire.runtime.docker;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a verify's checks reach on a real daemon, for each answer of the repository's internet setting. The host they
 * ask for is a small server on the default bridge, so no test depends on the internet.
 */
class DockerVerifyInternetIT {
    static final PublicationKey KEY = new PublicationKey("a".repeat(64));
    static final String HEAD = "b".repeat(40);
    static final String IMAGE = "busybox:1.37.0";
    private static final String FETCHED = "TEST-CHECK-TARGET";

    private final DockerUnits units = new DockerUnits();
    private final DockerRunRuntime runtime = units.runtime();
    private final UUID attempt = UUID.randomUUID();
    private RunHandle held;
    private EnterpriseEnvironment enterprise = EnterpriseEnvironment.NONE;

    @BeforeAll
    static void buildTheEgressProxyImage() {
        DockerUnits.buildTheEgressProxyImage();
    }

    @AfterEach
    void removeEverything() {
        try {
            if (held != null) {
                runtime.removeVerify(held, attempt);
                runtime.destroyHeld(held, KEY);
            }
        } finally {
            units.tearDown();
        }
    }

    private String startTarget() {
        return units.startOnTheBridge(IMAGE, List.of(), "sh", "-c",
                "mkdir -p /www && echo " + FETCHED + " > /www/index.html && exec httpd -f -p 80 -h /www");
    }

    /** One fetch, printed as a verdict line. Busybox wget reads the lower-case proxy variable. */
    private static String fetch(String label, String url, String proxyFlag) {
        return "if wget " + proxyFlag + " -T 5 -q -O - " + url + " 2>/dev/null | grep -q " + FETCHED + "; "
                + "then echo " + label + "-REACHED; else echo " + label + "-FAILED; fi";
    }

    private RunHandle heldBuild(String suffix) {
        String id = "TEST-verify-internet-" + suffix;
        ContainerSpec quiet = new ContainerSpec(IMAGE, List.of("sh", "-c", "true"), Map.of(),
                List.of(Mount.writable("ws", "/workspace"), Mount.writable("handoff", "/handoff")));
        RunUnitSpec spec = new RunUnitSpec(id, quiet, quiet,
                new ContainerSpec(IMAGE, List.of("sh", "-c", "true"), Map.of(), List.of(Mount.readOnly("handoff", "/handoff"))),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, 64L * 1024 * 1024, 500_000_000L, 16L * 1024 * 1024,
                Duration.ofSeconds(15));
        held = runtime.createHeld(spec, KEY);
        runtime.salvage(held);
        return held;
    }

    private VerifyUnitSpec verify(CheckInternet internet, String... commands) {
        String volume = VerifyUnitSpec.VOLUME_PREFIX + attempt;
        ContainerSpec prepare = new ContainerSpec(IMAGE,
                List.of("sh", "-c", "echo '{\"event\":\"prepared\",\"head\":\"" + HEAD + "\"}'"), Map.of(),
                List.of(Mount.readOnly("handoff", "/handoff"), Mount.writable(volume, "/workspace")));
        List<ContainerSpec> checks = List.of(commands).stream().map(command -> new ContainerSpec(IMAGE, List.of(command),
                Map.of(), List.of(Mount.writable(volume, "/workspace")), List.of("/bin/sh", "-c"))).toList();
        return new VerifyUnitSpec(held.runId(), attempt, prepare, checks, enterprise,
                64L * 1024 * 1024, 500_000_000L, 16L * 1024 * 1024, Duration.ofSeconds(90)).withInternet(internet);
    }

    private List<String> tailOf(CheckInternet internet, String command) {
        VerifyRun run = runtime.verifyHeld(held, KEY, verify(internet, command), () -> true);
        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare());
        assertEquals(1, run.checks().size(), "the check did not run");
        return run.checks().getFirst().tail();
    }

    /** A repository with no setting: an upgrade changes nothing for an install whose checks download. */
    @Test
    void withNoSettingACheckKeepsTheHostsNetwork() {
        String target = startTarget();
        heldBuild("as-installed");

        List<String> tail = tailOf(CheckInternet.AS_INSTALLED, fetch("DIRECT", "http://" + target + "/", "-Y off"));

        assertTrue(tail.contains("DIRECT-REACHED"), tail.toString());
    }

    @Test
    void aClosedCheckReachesNothing() {
        String target = startTarget();
        heldBuild("closed");

        List<String> tail = tailOf(CheckInternet.CLOSED, fetch("DIRECT", "http://" + target + "/", "-Y off"));

        assertTrue(tail.contains("DIRECT-FAILED"), "a closed check reached a neighbour on the bridge: " + tail);
    }

    /** A proxy variable in a container with no network would make every tool fail on a name it cannot resolve. */
    @Test
    void aClosedCheckKeepsTheDeploymentsTrustAndLosesItsProxyVariables() {
        enterprise = new EnterpriseEnvironment(List.of(),
                Map.of("HTTPS_PROXY", "http://proxy.corp.example.test:3128", "TEST_CA_VARIABLE", "TEST-value"));
        heldBuild("closed-corporate");
        String shows = "echo \"proxy=[$HTTPS_PROXY] ca=[$TEST_CA_VARIABLE]\"";

        assertEquals(List.of("proxy=[] ca=[TEST-value]"), tailOf(CheckInternet.CLOSED, shows));
        // The same attempt would find its own containers again, so they go first.
        runtime.removeVerify(held, attempt);
        assertEquals(List.of("proxy=[http://proxy.corp.example.test:3128] ca=[TEST-value]"),
                tailOf(CheckInternet.AS_INSTALLED, shows), "with no setting a check keeps the whole environment");
    }

    @Test
    void aProxiedCheckReachesAListedHostThroughItsProxyAndNoOtherWay() {
        String target = startTarget();
        heldBuild("listed");
        CheckInternet listed = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of(target)));

        List<String> tail = tailOf(listed, fetch("DIRECT", "http://" + target + "/", "-Y off") + "; "
                + fetch("PROXIED", "http://" + target + "/", "-Y on") + "; "
                + fetch("UNLISTED", "http://undeclared.example.invalid/", "-Y on") + "; echo \"java=$JAVA_TOOL_OPTIONS\"");

        assertTrue(tail.contains("DIRECT-FAILED"), "the check has a way out beside its proxy: " + tail);
        assertTrue(tail.contains("PROXIED-REACHED"), "the proxy did not let a listed host through: " + tail);
        assertTrue(tail.contains("UNLISTED-FAILED"), "the proxy let a host through that is not on the list: " + tail);
        assertTrue(tail.stream().anyMatch(line -> line.startsWith("java=") && line.contains("-Dhttps.proxyHost=spire-egress")),
                tail.toString());
    }

    /** The attempt's proxy and network are named for the attempt, and its removal takes both. */
    @Test
    void removingAProxiedAttemptLeavesNoProxyAndNoNetwork() {
        String target = startTarget();
        heldBuild("removed");
        CheckInternet open = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
        tailOf(open, fetch("PROXIED", "http://" + target + "/", "-Y on"));
        String network = DockerRunRuntime.volumeName(held.runId(), VerifyUnitSpec.VOLUME_PREFIX + attempt) + "-net";
        assertFalse(runtime.client().listNetworksCmd().withNameFilter(network).exec().isEmpty(), "no network was made");

        runtime.removeVerify(held, attempt);

        assertTrue(runtime.client().listNetworksCmd().withNameFilter(network).exec().isEmpty());
        assertTrue(runtime.client().listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.VERIFY_ATTEMPT_LABEL, attempt.toString())).exec().isEmpty());
    }
}
